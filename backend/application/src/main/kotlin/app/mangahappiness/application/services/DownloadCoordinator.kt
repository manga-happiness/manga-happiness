package app.mangahappiness.application.services

import app.mangahappiness.application.DownloadFiles
import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.RunnerLeases
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.RunnerLeaseKind
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.models.SourceWork
import app.mangahappiness.application.models.SourceWorkState
import app.mangahappiness.application.models.StoredPage
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.download.QueueSnapshot
import app.mangahappiness.domain.models.source.SourcePage
import app.mangahappiness.domain.services.DownloadBusinessService
import app.mangahappiness.domain.services.DownloadRetryBusinessService
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Single durable queue owner; tick performs only bounded control requests, bodies run on workers. */
class DownloadCoordinator(
    private val queue: QueueStore,
    private val settings: SettingsStore,
    private val runtime: SourceRuntime,
    private val sources: SourceService,
    private val files: DownloadFiles,
    private val now: () -> Long = System::currentTimeMillis,
    private val owner: String = UUID.randomUUID().toString(),
    private val workers: ExecutorService = Executors.newCachedThreadPool(),
    private val leases: RunnerLeases = RunnerLeases.NONE,
    private val log: WorkLog = WorkLog.NONE,
) : AutoCloseable {
    private class Transfer(
        val page: DownloadPage,
    ) {
        val cancelled = AtomicBoolean(false)
        val image = AtomicReference<SourceImage?>()
        val settlement = AtomicInteger(0)
        lateinit var future: Future<StoredPage>
    }

    private val admission = DownloadAdmissionService(queue, settings, owner, now)

    @Volatile private var blockedSources = emptySet<String>()

    fun presentationOrder(snapshot: QueueSnapshot): List<DownloadJob> = admission.presentationOrder(snapshot, blockedSources)

    @Synchronized
    fun bulkAction(
        downloads: DownloadService,
        action: String,
    ): Int {
        if (action == "resume") reconcileUserActions()
        return downloads.changeAll(action)
    }

    private val transfers = mutableMapOf<String, Transfer>()
    private var closed = false
    private var recovered = false

    @Synchronized
    fun writers(sourceId: String): List<String> =
        transfers.values
            .filter {
                queue.job(it.page.jobId)?.sourceId == sourceId &&
                    it.settlement.get() != 2
            }.map { it.page.jobId }
            .distinct()

    @Synchronized
    fun stopWriters(jobIds: Set<String>) {
        val operations = mutableSetOf<String>()
        for (id in jobIds) {
            queue.job(id)?.operationId?.let(operations::add)
            queue.pages(id).mapNotNullTo(operations) { it.operationId }
        }
        transfers.filterValues { it.page.jobId in jobIds }.keys.toList().forEach { operation ->
            stopTransfer(operation)
            operations += operation
        }
        operations.forEach(::cancel)
    }

    @Synchronized
    fun hasWriters(jobIds: Set<String>): Boolean = transfers.values.any { it.page.jobId in jobIds && it.settlement.get() != 2 }

    @Synchronized
    fun tick() {
        if (closed) return
        if (!recovered) recover()
        reconcileUserActions()
        collectTransfers()
        holdRunner()
        val state =
            try {
                sources.refreshState()
            } catch (_: SourceFailure) {
                return
            }
        val pending = queue.unfinished().filter { it.status != JobStatus.PAUSED }
        val unavailable =
            try {
                sources.unavailableSources(pending)
            } catch (_: SourceFailure) {
                return
            }
        for (job in queue.unfinished()) {
            if (job.sourceId !in unavailable && job.status in setOf(JobStatus.FETCHING_PAGES, JobStatus.WAITING_FOR_HUMAN) &&
                job.operationId != null &&
                job.nextAttemptAt <= now()
            ) {
                try {
                    metadataWork(job, runtime.work(job.operationId!!))
                } catch (failure: SourceFailure) {
                    metadataFailure(job, failure)
                }
            }
        }
        // One read of the queue with every page instead of two per job. Below, a page only moves to the
        // state of its own work, never to COMPLETE (collectTransfers above did that), so a chapter whose
        // pages are not all complete here cannot be complete after its turn.
        val queued = queue.snapshot()
        for (job in queued.jobs.filter { it.status != JobStatus.PAUSED }) {
            val pages = queued.pages[job.id].orEmpty()
            for (page in if (job.sourceId in unavailable) emptyList() else pages) {
                val operation = page.operationId ?: continue
                if (operation in transfers || page.nextAttemptAt > now()) continue
                if (page.status !in setOf(PageStatus.ADMITTED, PageStatus.DOWNLOADING, PageStatus.WAITING_FOR_HUMAN)) continue
                try {
                    if (page.leaseExpiresAt != null && page.leaseExpiresAt!! <= now()) {
                        cancel(operation)
                        pageFailure(page, SourceFailure("TIMEOUT", true))
                    } else {
                        pageWork(page, runtime.work(operation))
                    }
                } catch (failure: SourceFailure) {
                    pageFailure(page, failure)
                }
            }
            if (pages.isEmpty() || pages.any { it.status != PageStatus.COMPLETE }) continue
            val current = queue.job(job.id) ?: continue
            if (current.status == JobStatus.DOWNLOADING &&
                queue.pages(job.id).let { pages ->
                    pages.isNotEmpty() && pages.all { it.status == PageStatus.COMPLETE }
                }
            ) {
                save(current, JobStatus.PROCESSING)
            }
        }
        // A lost browser blocks its source while a job failed with it: Retry on that job resets the
        // session. A session restored as lost by a runner restart, with no such job, has nothing to
        // retry, so it must not hold queued work forever; a new challenge opens a new intervention.
        val blocked =
            state.sessions
                .filter {
                    it.status in setOf("AUTO_SOLVING", "WAITING_FOR_BROWSER", "WAITING_FOR_HUMAN", "VALIDATING") ||
                        (it.status == "BROWSER_LOST" && queue.hasFailure(it.sourceId, "BROWSER_LOST"))
                }.map { it.sourceId }
                .toSet() + queue.unfinished().filter { it.status == JobStatus.WAITING_FOR_HUMAN }.map { it.sourceId } + unavailable
        blockedSources = blocked
        val batch = admission.admit(blocked)
        for (job in batch.chapters.filter { it.status == JobStatus.FETCHING_PAGES }) {
            try {
                val preferences = settings.preferences(job.sourceId)
                if (preferences.isNotEmpty()) runtime.savePreferences(job.sourceId, preferences)
                metadataWork(
                    job,
                    runtime.beginPages(Chapter(job.chapterReference, job.mangaId, job.chapterName), job.operationId!!, job.sourceRevision),
                )
            } catch (failure: SourceFailure) {
                metadataFailure(job, failure)
            }
        }
        for (page in batch.pages) {
            val job = queue.job(page.jobId) ?: continue
            try {
                val session = state.sessions.firstOrNull { it.sourceId == job.sourceId }
                val work =
                    if (page.operationId in batch.existingOperations) {
                        runtime.work(page.operationId!!)
                    } else {
                        files.expect(page)
                        runtime.beginImage(
                            SourcePage(page.reference, job.chapterId, page.index),
                            page.operationId!!,
                            session?.id,
                            session?.generation,
                            job.sourceRevision,
                        )
                    }
                pageWork(page, work)
            } catch (failure: SourceFailure) {
                pageFailure(page, failure)
            }
        }
    }

    /** Running downloads keep the runner alive between their operations; queued ones only schedule a need. */
    private fun holdRunner() {
        val running =
            transfers.isNotEmpty() ||
                queue.unfinished().any { it.status in setOf(JobStatus.FETCHING_PAGES, JobStatus.DOWNLOADING) }
        if (running) leases.hold(RunnerLeaseKind.DOWNLOAD, QUEUE_LEASE) else leases.release(RunnerLeaseKind.DOWNLOAD, QUEUE_LEASE)
    }

    /** Previous-process leases are abandoned; complete pages are trusted only after checking their bytes. */
    private fun recover() {
        for (job in queue.unfinished()) {
            files.discardPartials(job.id)
            var complete = true
            // The time a site imposed holds across restarts.
            val waiting = DownloadRetryBusinessService.waitsForSite(job, now())
            for (page in queue.pages(job.id)) {
                if (page.status == PageStatus.COMPLETE && files.verify(page)) continue
                complete = false
                page.operationId?.let(::cancel)
                queue.updatePage(
                    page.copy(
                        status = PageStatus.PENDING,
                        operationId = null,
                        leaseOwner = null,
                        leaseExpiresAt = null,
                        fileName = null,
                        contentType = null,
                        bytes = null,
                        checksum = null,
                        nextAttemptAt = if (waiting) page.nextAttemptAt else 0,
                    ),
                )
            }
            job.operationId?.let(::cancel)
            if (job.status != JobStatus.PAUSED && (job.status != JobStatus.PROCESSING || !complete)) {
                save(
                    job.copy(operationId = null, interventionId = null, nextAttemptAt = if (waiting) job.nextAttemptAt else 0),
                    JobStatus.QUEUED,
                )
            }
        }
        recovered = true
    }

    private fun reconcileUserActions() {
        for ((operation, transfer) in transfers.toMap()) {
            val job = queue.job(transfer.page.jobId)
            val page = queue.pages(transfer.page.jobId).firstOrNull { it.id == transfer.page.id }
            if (job == null || job.status.terminal || job.status == JobStatus.PAUSED || page?.operationId != operation) {
                stopTransfer(operation)
                cancel(operation)
            }
        }
        // Only the paused and finished jobs that still hold work, each released once: never the
        // whole history on every pass.
        for (job in queue.settledHoldingWork()) {
            job.operationId?.let(::cancel)
            if (job.operationId != null) queue.updateJob(job.copy(operationId = null))
            val inFlight =
                queue.pages(job.id).filter {
                    it.status in setOf(PageStatus.ADMITTED, PageStatus.DOWNLOADING, PageStatus.WAITING_FOR_HUMAN)
                }
            for (page in inFlight) {
                page.operationId?.let { operation ->
                    stopTransfer(operation)
                    cancel(operation)
                }
            }
            if (inFlight.isNotEmpty()) queue.releaseInFlightPages(job.id)
        }
    }

    private fun metadataWork(
        original: DownloadJob,
        work: SourceWork,
    ) {
        val job = queue.job(original.id) ?: return
        if (job.operationId != work.id || job.status !in setOf(JobStatus.FETCHING_PAGES, JobStatus.WAITING_FOR_HUMAN)) return
        when (work.state) {
            SourceWorkState.RUNNING -> {
                return
            }

            SourceWorkState.WAITING -> {
                save(job.copy(sessionId = work.sessionId, interventionId = work.interventionId), JobStatus.WAITING_FOR_HUMAN)
            }

            SourceWorkState.COMPLETE -> {
                val pages = runtime.pages(work.id)
                val old = queue.pages(job.id)
                if (old.any { it.status in setOf(PageStatus.ADMITTED, PageStatus.DOWNLOADING) }) return
                if (pages.isEmpty() || pages.map { it.index } != pages.indices.toList() ||
                    pages.any { it.chapterId != job.chapterId || it.reference.sourceId != job.sourceId } ||
                    (old.isNotEmpty() && old.map { it.id to it.index } != pages.map { it.reference.id to it.index })
                ) {
                    throw SourceFailure("INVALID_PAGE_IDENTITY")
                }
                queue.replacePages(job.id, pages.map { DownloadPage(job.id, it.reference.id, it.index, it.reference) })
                save(
                    job.copy(
                        operationId = null,
                        sessionId = work.sessionId,
                        interventionId = null,
                        sourcePageCount = pages.size,
                        refreshPages = false,
                        errorCode = null,
                        nextAttemptAt = 0,
                    ),
                    JobStatus.QUEUED,
                )
            }

            else -> {
                metadataFailure(job, failure(work))
            }
        }
    }

    private fun metadataFailure(
        original: DownloadJob,
        failure: SourceFailure,
    ) {
        val job = queue.job(original.id) ?: return
        if (job.operationId != original.operationId || job.status !in setOf(JobStatus.FETCHING_PAGES, JobStatus.WAITING_FOR_HUMAN)) return
        val recoveryError = terminalRecovery(job, failure, job.status == JobStatus.WAITING_FOR_HUMAN)
        if (recoveryError != null) {
            save(job.copy(errorCode = recoveryError, operationId = null, nextAttemptAt = 0), JobStatus.FAILED)
            return
        }
        val decision = DownloadRetryBusinessService.afterMetadataFailure(job, failure.code, failure.retryable, now(), failure.pausedUntil)
        save(decision.job, decision.target)
    }

    private fun pageWork(
        page: DownloadPage,
        work: SourceWork,
    ) {
        val job = queue.job(page.jobId) ?: return
        if (job.status.terminal || job.status == JobStatus.PAUSED) {
            cancel(work.id)
            return
        }
        when (work.state) {
            SourceWorkState.RUNNING -> {
                return
            }

            SourceWorkState.WAITING -> {
                queue.finishPage(page.copy(status = PageStatus.WAITING_FOR_HUMAN, leaseOwner = null, leaseExpiresAt = null), work.id)
                save(job.copy(sessionId = work.sessionId, interventionId = work.interventionId), JobStatus.WAITING_FOR_HUMAN)
            }

            SourceWorkState.IMAGE_READY -> {
                if (page.status == PageStatus.WAITING_FOR_HUMAN) {
                    queue.finishPage(page.copy(status = PageStatus.PENDING, nextAttemptAt = 0), work.id)
                    if (job.status == JobStatus.WAITING_FOR_HUMAN && job.operationId == null) {
                        save(job.copy(interventionId = null, errorCode = null), JobStatus.QUEUED)
                    }
                } else {
                    startTransfer(page)
                }
            }

            else -> {
                pageFailure(page, failure(work))
            }
        }
    }

    private fun startTransfer(page: DownloadPage) {
        val operation = page.operationId!!
        if (operation in transfers) return
        if (!queue.finishPage(page.copy(status = PageStatus.DOWNLOADING), operation)) return
        val transfer = Transfer(page)
        transfer.future =
            workers.submit(
                Callable {
                    if (!transfer.settlement.compareAndSet(0, 1)) throw java.util.concurrent.CancellationException()
                    try {
                        runtime.image(operation).use { image ->
                            transfer.image.set(image)
                            try {
                                files.receive(page, image) { transfer.cancelled.get() || Thread.currentThread().isInterrupted }
                            } finally {
                                transfer.image.set(null)
                            }
                        }
                    } finally {
                        transfer.settlement.set(2)
                    }
                },
            )
        transfers[operation] = transfer
    }

    private fun collectTransfers() {
        for ((operation, transfer) in transfers.toMap()) {
            if (transfer.cancelled.get()) {
                if (transfer.settlement.get() == 2) transfers.remove(operation)
                continue
            }
            if (!transfer.future.isDone && transfer.page.leaseExpiresAt!! <= now()) {
                stopTransfer(operation)
                cancel(operation)
                pageFailure(transfer.page, SourceFailure("TIMEOUT", true))
                continue
            }
            if (!transfer.future.isDone || transfer.settlement.get() != 2) continue
            transfers.remove(operation)
            try {
                val stored = transfer.future.get()
                queue.finishPage(
                    transfer.page.copy(
                        status = PageStatus.COMPLETE,
                        fileName = stored.fileName,
                        contentType = stored.contentType,
                        bytes = stored.bytes,
                        checksum = stored.checksum,
                        leaseOwner = null,
                        leaseExpiresAt = null,
                        errorCode = null,
                    ),
                    operation,
                )
            } catch (error: Exception) {
                val cause = error.cause ?: error
                val failure =
                    when (cause) {
                        is SourceFailure -> cause
                        is FileFailure -> SourceFailure(cause.code, true)
                        is IOException -> SourceFailure("TRANSFER_INTERRUPTED", true)
                        else -> SourceFailure("TRANSFER_FAILED", true)
                    }
                pageFailure(transfer.page, failure)
            }
        }
    }

    private fun pageFailure(
        original: DownloadPage,
        failure: SourceFailure,
    ) {
        val job = queue.job(original.jobId) ?: return
        val page = queue.pages(job.id).firstOrNull { it.id == original.id } ?: return
        val operation = original.operationId ?: return
        if (page.operationId != operation || job.status.terminal || job.status == JobStatus.PAUSED) return
        val recoveryError = terminalRecovery(job, failure, page.status == PageStatus.WAITING_FOR_HUMAN)
        if (recoveryError != null) {
            queue.finishPage(
                page.copy(
                    status = PageStatus.FAILED,
                    operationId = null,
                    leaseOwner = null,
                    leaseExpiresAt = null,
                    errorCode = recoveryError,
                ),
                operation,
            )
            save(job.copy(errorCode = recoveryError), JobStatus.FAILED)
            return
        }
        val failed = DownloadRetryBusinessService.afterPageFailure(page, failure.code, failure.retryable, now(), failure.pausedUntil)
        queue.finishPage(failed, operation)
        DownloadRetryBusinessService.jobAfterPageFailure(job, failed, now())?.let { save(it.job, it.target) }
    }

    private fun terminalRecovery(
        job: DownloadJob,
        failure: SourceFailure,
        waiting: Boolean,
    ): String? {
        if (failure.code in setOf("BROWSER_LOST", "INTERVENTION_EXPIRED")) return failure.code
        // The site makes its visitors wait, however the verification that found it ended.
        if (failure.code == DownloadRetryBusinessService.SOURCE_LIMITED) return null
        if (!waiting) return null
        // The operation waiting for a person vanished with its runner generation: its browser and
        // intervention are gone, so the work needs an explicit new attempt (Retry).
        if (failure.code == "OPERATION_NOT_FOUND") return "BROWSER_LOST"
        val intervention = queue.interventions().firstOrNull { it.id == job.interventionId }
        val state = intervention?.state ?: queue.sessions().firstOrNull { it.id == job.sessionId }?.status
        return when (state) {
            "BROWSER_LOST" -> "BROWSER_LOST"
            "EXPIRED" -> "INTERVENTION_EXPIRED"
            "CANCELLED" -> cancelledRecovery(intervention?.endReason, failure)
            else -> if (failure.code == "CANCELLED") "CANCELLED" else null
        }
    }

    /**
     * Why a verification in state `CANCELLED` ended: that state also covers the ends nobody asked for, whose
     * download must not read as cancelled. The source's own error, when it has one, says more than the browser's.
     */
    private fun cancelledRecovery(
        endReason: String?,
        failure: SourceFailure,
    ): String =
        when (endReason) {
            "SERVER_BLOCKED" -> "SERVER_BLOCKED"
            "BROWSER_FAILED" -> failure.code.takeUnless { it in BROWSER_ENDS } ?: "BROWSER_FAILED"
            else -> "CANCELLED"
        }

    private fun failure(work: SourceWork) =
        SourceFailure(
            work.errorCode ?: when (work.state) {
                SourceWorkState.LOST -> "OPERATION_NOT_FOUND"
                SourceWorkState.CANCELLED -> "CANCELLED"
                else -> "SOURCE_FAILED"
            },
            work.retryable,
            pausedUntil = work.pausedUntil,
        )

    private fun save(
        job: DownloadJob,
        status: JobStatus,
    ) = log.within(context(job)) {
        val current = queue.job(job.id) ?: return@within
        if (current.revision != job.revision || (current == job && current.status == status)) return@within
        queue.updateJob(DownloadBusinessService.transition(job, status, now()))
        if (status == JobStatus.FAILED) log.warn("Download failed code=${job.errorCode ?: "UNKNOWN"}")
        if (status == JobStatus.QUEUED && current.status != status &&
            DownloadRetryBusinessService.waitsForSite(job.copy(status = status), now())
        ) {
            log.info("Download waits for its site until=${Instant.ofEpochMilli(job.nextAttemptAt)}")
        }
    }

    private fun context(job: DownloadJob) = mapOf("source" to job.sourceId, "job" to job.id)

    private fun cancel(operation: String) {
        try {
            runtime.cancel(operation)
        } catch (_: SourceFailure) {
            // Reconciled again from durable state.
        }
    }

    private fun stopTransfer(operation: String) {
        val transfer = transfers[operation] ?: return
        transfer.cancelled.set(true)
        transfer.settlement.compareAndSet(0, 2)
        try {
            transfer.image.get()?.close()
        } catch (_: IOException) {
            // Cancellation closes the socket too.
        }
        transfer.future.cancel(true)
        if (transfer.settlement.get() == 2) transfers.remove(operation)
    }

    @Synchronized
    override fun close() {
        closed = true
        transfers.keys.toList().forEach {
            stopTransfer(it)
            cancel(it)
        }
        workers.shutdownNow()
        workers.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)
        leases.release(RunnerLeaseKind.DOWNLOAD, QUEUE_LEASE)
    }

    private companion object {
        const val QUEUE_LEASE = "queue"

        /** Codes a waiting operation ends with when only its verification browser failed. */
        val BROWSER_ENDS = setOf("CANCELLED", "INTERNAL_ERROR", "INTERVENTION_REQUIRED")
    }
}
