package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.QueueFailure
import app.mangahappiness.application.models.ChapterOutput
import app.mangahappiness.application.models.JobHistory
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.download.QueueEvent
import app.mangahappiness.domain.models.download.QueueSnapshot
import app.mangahappiness.domain.models.library.LibraryAdmission
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.InstallationStatus
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationKind
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.domain.models.source.session.SourceSession
import app.mangahappiness.domain.services.DownloadBusinessService
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.storage.CatalogJson
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.AttemptsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.JobsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.PagesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.QueueEventsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceAdmissionBarriersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceInstallationsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceJobCleanupTable
import app.mangahappiness.infrastructure.storage.field
import app.mangahappiness.infrastructure.storage.isText
import app.mangahappiness.infrastructure.storage.scalar
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.case
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.exists
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.intLiteral
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.minus
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.andWhere
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

internal class QueuePersistenceAdapter(
    private val db: BusinessDatabase,
    private val events: QueueEventWriter,
    private val publicState: PublicStatePersistence,
    private val now: () -> Long,
    private val domainEvents: DomainEventWriter? = null,
    private val personalDownloadEvents: PersonalDownloadWebhookEvents? = null,
    private val chapterUpdates: ChapterUpdateEvents? = null,
    private val folderEvents: WorkFolderEvents = WorkFolderEvents(db),
) : QueueStore {
    override fun jobs(): List<DownloadJob> = db.read { allJobs() }

    override fun job(id: String): DownloadJob? = db.read { jobRow(id)?.let(::downloadJob) }

    override fun pages(jobId: String): List<DownloadPage> =
        db.read {
            val job = jobRow(jobId) ?: return@read emptyList()
            pages(jobId, job[JobsTable.sourceId])
        }

    override fun submit(job: DownloadJob): DownloadJob = submit(job, null)

    override fun submit(
        job: DownloadJob,
        libraryAdmission: LibraryAdmission?,
    ): DownloadJob = db.write { admit(job, libraryAdmission) }

    override fun admitReadahead(
        jobs: List<DownloadJob>,
        libraryAdmission: LibraryAdmission,
    ): List<DownloadJob> =
        db.write {
            jobs.mapNotNull { job ->
                checkAdmission(job, libraryAdmission)
                val admitted = withLibraryChapter(job)
                val identity = ChapterIdentity(job.sourceId, job.mangaId, job.chapterId)
                if (DownloadedChapterRecords
                        .occupied(
                            admitted.libraryId,
                            admitted.chapterKey,
                            admitted.chapterNumber,
                            identity,
                        ).isNotEmpty() ||
                    DownloadedChapterRecords.occupied(null, null, null, identity).isNotEmpty() ||
                    activeJob(admitted, matchKey = true) != null
                ) {
                    null
                } else {
                    insertJob(admitted)
                }
            }
        }

    /** Admits [job] in the caller's transaction, or returns the active job for the same chapter. */
    private fun admit(
        job: DownloadJob,
        libraryAdmission: LibraryAdmission?,
    ): DownloadJob {
        checkAdmission(job, libraryAdmission)
        activeJob(job)?.let { return downloadJob(it) }
        return insertJob(withLibraryChapter(job))
    }

    private fun checkAdmission(
        job: DownloadJob,
        libraryAdmission: LibraryAdmission?,
    ) {
        checkSourceAdmission(job)
        checkWorkAdmission(job, libraryAdmission?.libraryId)
        if (libraryAdmission != null) {
            val current = libraryEntry(libraryAdmission.libraryId)
            if (current?.get(ServerLibraryEntriesTable.bindingRevision) != libraryAdmission.bindingRevision ||
                current[ServerLibraryEntriesTable.sourceId] != job.sourceId ||
                current[ServerLibraryEntriesTable.mangaId] != job.mangaId
            ) {
                throw QueueFailure("STALE_LIBRARY_BINDING")
            }
        }
        require(job.sourceId == job.chapterReference.sourceId && job.chapterId == job.chapterReference.id)
    }

    private fun withLibraryChapter(job: DownloadJob): DownloadJob {
        val libraryId = LibraryWorks.boundLibraryId(job.sourceId, job.mangaId)
        return job.copy(libraryId = libraryId, chapterKey = job.chapterKey ?: chapterKey(libraryId, job.chapterId))
    }

    private fun insertJob(job: DownloadJob): DownloadJob {
        check(jobRow(job.id) == null) { "Download job already exists" }
        JobsTable.insert { writeJob(it, job) }
        events.append("job", job.id)
        chapterUpdates?.changed(job.libraryId)
        return job
    }

    override fun updateJob(job: DownloadJob): Boolean = db.write { update(job) != null }

    override fun changeUnfinished(
        target: JobStatus,
        at: Long,
    ): List<DownloadJob> =
        db.write {
            unfinishedJobs().mapNotNull { job ->
                DownloadBusinessService.bulkTransition(job, target, at)?.let { checkNotNull(update(it)) }
            }
        }

    override fun complete(
        job: DownloadJob,
        output: ChapterOutput,
    ): Boolean =
        db.write {
            require(job.status in completed)
            val prior = jobRow(job.id)?.let(::downloadJob) ?: return@write false
            if (prior.status != JobStatus.PROCESSING) return@write false
            val saved = update(job) ?: return@write false
            DownloadedChapterRecords.register(
                DownloadedChapter(
                    id = saved.id,
                    libraryId = saved.libraryId,
                    chapterKey = saved.chapterKey,
                    sourceId = saved.sourceId,
                    mangaId = saved.mangaId,
                    chapterId = saved.chapterId,
                    chapterNumber = saved.chapterNumber,
                    // The name in the output's ComicInfo.xml, which is the one of the work's folder.
                    mangaTitle = output.series ?: saved.mangaTitle,
                    chapterName = saved.chapterName,
                    relativePath = output.path,
                    format = OutputFormat.of(saved.options.saveAsCbz),
                    fileCount = output.outputFileCount,
                    bytes = output.bytes,
                    origin = DownloadOrigin.DOWNLOADED,
                    createdAt = saved.updatedAt,
                ),
                now(),
            )
            if (WorkFolderRecords.waits(saved.id)) folderEvents.waiting()
            events.append("downloaded", saved.id)
            true
        }

    /** Saves [job] in the caller's transaction when it still has its revision; the saved job, or null. */
    private fun update(job: DownloadJob): DownloadJob? {
        val priorRow = jobRow(job.id) ?: return null
        val prior = downloadJob(priorRow)
        if (prior.sourceId != job.sourceId || prior.sourceRevision != job.sourceRevision ||
            prior.chapterReference != job.chapterReference || (prior.status.terminal && !job.status.terminal)
        ) {
            return null
        }
        if (advance(job.id, job.revision, prior.status) != 1) return null
        val saved = job.copy(revision = job.revision + 1, libraryId = prior.libraryId, chapterKey = keyOf(prior))
        JobsTable.update({ JobsTable.id eq priorRow[JobsTable.id] }) { writeJob(it, saved) }
        events.append("job", job.id)
        webhookEvents(prior, saved)
        if (!prior.status.terminal && saved.status.terminal) chapterUpdates?.changed(saved.libraryId)
        return saved
    }

    /** A job that leaves the queue started; a job that reaches a final state finished. */
    private fun webhookEvents(
        prior: DownloadJob,
        job: DownloadJob,
    ) {
        val writer = domainEvents ?: return
        // The job as it is now, since it keeps changing, or leaves the history, before dispatch.
        val payload = DownloadEventPayloads.of(job)
        if (prior.status == JobStatus.QUEUED && job.status != JobStatus.QUEUED && !job.status.terminal) {
            writer.append("download.started", "${job.id}:${job.failures}", job.libraryId, payload)
        }
        if (!prior.status.terminal && job.status.terminal) {
            writer.append("download.finished", "${job.id}:${job.revision}", job.libraryId, payload)
            if (job.status == JobStatus.COMPLETED || job.status == JobStatus.COMPLETED_WITH_WARNING) {
                if (job.origin == JobOrigin.AUTOMATIC) {
                    writer.append("new_chapter.downloaded", job.id, job.libraryId, payload)
                }
                personalDownloadEvents?.append(job)
            }
        }
    }

    override fun retryJob(job: DownloadJob): Boolean =
        db.write {
            require(job.status == JobStatus.QUEUED)
            checkSourceAdmission(job)
            checkWorkAdmission(job, jobRow(job.id)?.get(JobsTable.libraryId))
            if (activeJob(job)?.get(JobsTable.externalId)?.let { it != job.id } == true) return@write false
            val priorRow = jobRow(job.id) ?: return@write false
            val prior = downloadJob(priorRow)
            // A failed job, or one that is queued only until the time its site imposed.
            if (prior.status !in setOf(JobStatus.FAILED, JobStatus.QUEUED)) return@write false
            if (advance(job.id, job.revision, prior.status) != 1) return@write false
            val saved = job.copy(revision = job.revision + 1, libraryId = prior.libraryId, chapterKey = keyOf(prior))
            JobsTable.update({ JobsTable.id eq priorRow[JobsTable.id] }) { writeJob(it, saved) }
            PagesTable.update({ (PagesTable.jobId eq job.id) and (PagesTable.status neq PageStatus.COMPLETE.name) }) {
                it[status] = PageStatus.PENDING.name
                it[attempts] = 0
                it[operationId] = null
                it[leaseOwner] = null
                it[leaseExpiresAt] = null
                it[nextAttemptAt] = 0
                it[errorCode] = null
            }
            events.append("job", job.id)
            chapterUpdates?.changed(saved.libraryId)
            true
        }

    override fun replacePages(
        jobId: String,
        pages: List<DownloadPage>,
    ) = db.write {
        val job = jobRow(jobId) ?: return@write
        if (JobStatus.valueOf(job[JobsTable.status]).terminal) return@write
        val sourceId = job[JobsTable.sourceId]
        require(pages.distinctBy { it.id }.size == pages.size && pages.distinctBy { it.index }.size == pages.size)
        require(pages.all { it.jobId == jobId && it.reference.sourceId == sourceId && it.index >= 0 })
        val prior = pageRows(jobId).associateBy { it[PagesTable.externalId] }
        // Moves every index below zero so the new order never collides with the old one.
        PagesTable.update({ PagesTable.jobId eq jobId }) { it[sourceIndex] = intLiteral(-1) - sourceIndex }
        for (incoming in pages) {
            val existingRow = prior[incoming.id]
            val existing = existingRow?.let { downloadPage(it, sourceId) }
            val value =
                if (existing?.status == PageStatus.COMPLETE) {
                    existing.copy(index = incoming.index, reference = incoming.reference)
                } else {
                    incoming.copy(
                        attempts = existing?.attempts ?: incoming.attempts,
                        nextAttemptAt = existing?.nextAttemptAt ?: incoming.nextAttemptAt,
                    )
                }
            if (existingRow == null) {
                PagesTable.insert { writePage(it, value) }
            } else {
                PagesTable.update({ PagesTable.id eq existingRow[PagesTable.id] }) { writePage(it, value) }
            }
        }
        val removed = (prior.keys - pages.map { it.id }.toSet()).map { prior.getValue(it)[PagesTable.id] }
        if (removed.isNotEmpty()) PagesTable.deleteWhere { PagesTable.id inList removed }
        events.append("pages", jobId)
    }

    override fun updatePage(page: DownloadPage) =
        db.write {
            val job = jobRow(page.jobId) ?: return@write
            if (JobStatus.valueOf(job[JobsTable.status]).terminal) return@write
            val saved = checkNotNull(pageRow(page.jobId, page.id)) { "Unknown download page" }
            PagesTable.update({ PagesTable.id eq saved[PagesTable.id] }) { writePage(it, page) }
            events.append("page", page.jobId)
        }

    override fun admitPage(
        page: DownloadPage,
        jobRevision: Long,
    ): Boolean =
        db.write {
            require(page.status == PageStatus.ADMITTED)
            val operationId = requireNotNull(page.operationId)
            val leaseOwner = requireNotNull(page.leaseOwner)
            val expiresAt = requireNotNull(page.leaseExpiresAt)
            val downloading =
                JobsTable.select(JobsTable.id).where {
                    (JobsTable.externalId eq page.jobId) and (JobsTable.revision eq jobRevision) and
                        (JobsTable.status eq JobStatus.DOWNLOADING.name)
                }
            val changed =
                PagesTable.update({
                    (PagesTable.jobId eq page.jobId) and (PagesTable.externalId eq page.id) and
                        (PagesTable.status eq PageStatus.PENDING.name) and exists(downloading)
                }) {
                    it[status] = PageStatus.ADMITTED.name
                    it[PagesTable.operationId] = operationId
                    it[PagesTable.leaseOwner] = leaseOwner
                    it[leaseExpiresAt] = expiresAt
                }
            if (changed != 1) return@write false
            val attempt = AttemptsTable.selectAll().where { AttemptsTable.externalId eq operationId }.singleOrNull()
            if (attempt == null) {
                AttemptsTable.insert {
                    it[externalId] = operationId
                    it[jobId] = page.jobId
                    it[pageId] = page.id
                    it[AttemptsTable.operationId] = operationId
                    it[startedAt] = now()
                    it[AttemptsTable.expiresAt] = expiresAt
                    it[status] = PageStatus.ADMITTED.name
                }
            } else {
                AttemptsTable.update({ AttemptsTable.id eq attempt[AttemptsTable.id] }) {
                    it[AttemptsTable.expiresAt] = expiresAt
                    it[status] = PageStatus.ADMITTED.name
                }
            }
            events.append("page", page.jobId)
            true
        }

    override fun finishPage(
        page: DownloadPage,
        operationId: String,
    ): Boolean =
        db.write {
            val open =
                JobsTable.select(JobsTable.id).where {
                    (JobsTable.externalId eq page.jobId) and (JobsTable.status notInList blockedResults.map { it.name })
                }
            val accepted =
                PagesTable.update({
                    (PagesTable.jobId eq page.jobId) and (PagesTable.externalId eq page.id) and
                        (PagesTable.operationId eq operationId) and exists(open)
                }) { it[PagesTable.operationId] = PagesTable.operationId }
            if (accepted != 1) return@write false
            val saved = checkNotNull(pageRow(page.jobId, page.id))
            PagesTable.update({ PagesTable.id eq saved[PagesTable.id] }) { writePage(it, page) }
            AttemptsTable.update({ AttemptsTable.operationId eq operationId }) { it[status] = page.status.name }
            events.append("page", page.jobId)
            true
        }

    override fun unfinished(): List<DownloadJob> = db.read { unfinishedJobs() }

    // Selected by the unfinished statuses (never "not terminal"), so `jobs_status` reads only the active queue.
    private fun unfinishedJobs(): List<DownloadJob> =
        JobsTable
            .selectAll()
            .where { JobsTable.status inList unfinishedStatuses }
            .orderBy(JobsTable.createdAt to SortOrder.ASC, JobsTable.externalId to SortOrder.ASC)
            .map(::downloadJob)

    override fun settledHoldingWork(): List<DownloadJob> =
        db.read {
            val holding =
                JobsTable.select(JobsTable.externalId).where { JobsTable.operationId.isNotNull() }.map { it[JobsTable.externalId] } +
                    PagesTable
                        .select(PagesTable.jobId)
                        .where { PagesTable.status inList inFlightPages }
                        .withDistinct()
                        .map { it[PagesTable.jobId] }
            if (holding.isEmpty()) return@read emptyList()
            JobsTable
                .selectAll()
                .where { (JobsTable.externalId inList holding.distinct()) and (JobsTable.status inList blockedResults.map { it.name }) }
                .orderBy(JobsTable.createdAt to SortOrder.ASC, JobsTable.externalId to SortOrder.ASC)
                .map(::downloadJob)
        }

    override fun releaseInFlightPages(jobId: String) =
        db.write {
            val settled =
                JobsTable.select(JobsTable.id).where {
                    (JobsTable.externalId eq jobId) and (JobsTable.status inList blockedResults.map { it.name })
                }
            val released =
                PagesTable.update({ (PagesTable.jobId eq jobId) and (PagesTable.status inList inFlightPages) and exists(settled) }) {
                    it[status] = PageStatus.PENDING.name
                    it[operationId] = null
                    it[leaseOwner] = null
                    it[leaseExpiresAt] = null
                }
            if (released > 0) events.append("page", jobId)
        }

    override fun hasFailure(
        sourceId: String,
        errorCode: String,
    ): Boolean =
        db.read {
            JobsTable
                .select(JobsTable.id)
                .where {
                    (JobsTable.status eq JobStatus.FAILED.name) and (JobsTable.sourceId eq sourceId) and
                        (JobsTable.errorCode eq errorCode)
                }.limit(1)
                .any()
        }

    override fun history(
        page: Int,
        size: Int,
        origin: JobOrigin?,
        orderUnfinished: (QueueSnapshot) -> List<DownloadJob>,
        filter: ((List<DownloadJob>) -> List<DownloadJob>)?,
    ): JobHistory =
        db.read {
            require(page >= 1 && size >= 1)
            val pending = orderUnfinished(queueSnapshot()).filter { origin == null || it.origin == origin }
            val history = JobsTable.selectAll().where { JobsTable.status inList terminal.map { it.name } }
            origin?.let { history.andWhere { JobsTable.origin eq it.name } }
            val successful = case().When(JobsTable.status inList completed.map { it.name }, intLiteral(1)).Else(intLiteral(0))
            val ordered =
                history.orderBy(
                    successful to SortOrder.DESC,
                    JobsTable.updatedAt to SortOrder.DESC,
                    JobsTable.externalId to SortOrder.DESC,
                )
            val offset = (page - 1) * size
            val (jobs, total) =
                if (filter == null) {
                    val count = pending.size + history.count().toInt()
                    val head = pending.drop(offset).take(size)
                    val tail =
                        if (head.size < size) {
                            ordered.limit(size - head.size).offset((offset - pending.size).coerceAtLeast(0).toLong()).map(::downloadJob)
                        } else {
                            emptyList()
                        }
                    (head + tail) to count
                } else {
                    val matching = filter(pending + ordered.map(::downloadJob))
                    matching.drop(offset).take(size) to matching.size
                }
            val byStatus =
                JobsTable
                    .select(JobsTable.status, JobsTable.id.count())
                    .groupBy(JobsTable.status)
                    .associate { JobStatus.valueOf(it[JobsTable.status]) to it[JobsTable.id.count()].toInt() }
            JobHistory(
                jobs,
                total,
                unfinished = byStatus.filterKeys { !it.terminal }.values.sum(),
                completed = byStatus.filterKeys { it in completed }.values.sum(),
                waiting = byStatus[JobStatus.WAITING_FOR_HUMAN] ?: 0,
                finished = byStatus.filterKeys { it.terminal }.values.sum(),
            )
        }

    override fun deleteJob(id: String) =
        db.write {
            val row = jobRow(id) ?: throw QueueFailure("JOB_NOT_FOUND")
            if (!JobStatus.valueOf(row[JobsTable.status]).terminal) throw QueueFailure("INVALID_STATE")
            if (pendingCleanup(id)) throw QueueFailure("JOB_CLEANUP_PENDING")
            delete(id)
        }

    override fun redo(
        previous: DownloadJob,
        replacement: DownloadJob,
    ): DownloadJob =
        db.write {
            val row = jobRow(previous.id) ?: throw QueueFailure("JOB_NOT_FOUND")
            val status = JobStatus.valueOf(row[JobsTable.status])
            if (status != JobStatus.FAILED && status != JobStatus.CANCELLED) throw QueueFailure("INVALID_STATE")
            if (row[JobsTable.revision] != previous.revision) throw QueueFailure("STALE_JOB")
            if (pendingCleanup(previous.id)) throw QueueFailure("JOB_CLEANUP_PENDING")
            val admitted = admit(replacement, null)
            if (admitted.id == replacement.id) delete(previous.id)
            admitted
        }

    override fun clearHistory(): Int =
        db.write {
            val pending =
                SourceJobCleanupTable
                    .select(SourceJobCleanupTable.jobId)
                    .where { SourceJobCleanupTable.complete eq 0 }
                    .mapTo(mutableSetOf()) { it[SourceJobCleanupTable.jobId] }
            val finished =
                JobsTable
                    .select(JobsTable.externalId)
                    .where { JobsTable.status inList terminal.map { it.name } }
                    .map { it[JobsTable.externalId] }
                    .filter { it !in pending }
            finished.chunked(500).forEach { chunk ->
                SourceJobCleanupTable.deleteWhere { SourceJobCleanupTable.jobId inList chunk }
                AttemptsTable.deleteWhere { AttemptsTable.jobId inList chunk }
                PagesTable.deleteWhere { PagesTable.jobId inList chunk }
                JobsTable.deleteWhere { JobsTable.externalId inList chunk }
            }
            if (finished.isNotEmpty()) events.append("history", null)
            finished.size
        }

    /** Whether an uninstallation still has to clean job [id]. */
    private fun pendingCleanup(id: String): Boolean =
        SourceJobCleanupTable.selectAll().where { (SourceJobCleanupTable.jobId eq id) and (SourceJobCleanupTable.complete eq 0) }.any()

    /** Deletes finished job [id] with its pages, attempts and settled cleanups, in the caller's transaction. */
    private fun delete(id: String) {
        SourceJobCleanupTable.deleteWhere { SourceJobCleanupTable.jobId eq id }
        AttemptsTable.deleteWhere { AttemptsTable.jobId eq id }
        PagesTable.deleteWhere { PagesTable.jobId eq id }
        JobsTable.deleteWhere { JobsTable.externalId eq id }
        events.append("job", id)
    }

    override fun events(after: Long): List<QueueEvent> {
        if (after >= Int.MAX_VALUE) return emptyList()
        val from = after.coerceAtLeast(0).toInt()
        return db.read {
            QueueEventsTable
                .selectAll()
                .where { QueueEventsTable.id greater from }
                .orderBy(QueueEventsTable.id to SortOrder.ASC)
                .limit(1000)
                .map {
                    QueueEvent(
                        it[QueueEventsTable.id].toLong(),
                        it[QueueEventsTable.kind],
                        it[QueueEventsTable.jobId],
                        it[QueueEventsTable.createdAt],
                    )
                }
        }
    }

    override fun cursor(): Long = db.read { lastEventId() }

    override fun downloadedCursor(): Long =
        db.read {
            QueueEventsTable
                .select(QueueEventsTable.id)
                .where { QueueEventsTable.kind eq "downloaded" }
                .orderBy(QueueEventsTable.id to SortOrder.DESC)
                .limit(1)
                .firstOrNull()
                ?.get(QueueEventsTable.id)
                ?.toLong() ?: 0L
        }

    override fun snapshot(): QueueSnapshot = db.read { queueSnapshot() }

    /** The unfinished jobs with their pages, read in one query instead of one per job. */
    private fun queueSnapshot(): QueueSnapshot {
        val saved = unfinishedJobs()
        val sources = saved.associate { it.id to it.sourceId }
        val rows =
            PagesTable
                .join(JobsTable, JoinType.INNER, PagesTable.jobId, JobsTable.externalId)
                .select(PagesTable.columns)
                .where { JobsTable.status inList unfinishedStatuses }
                .orderBy(PagesTable.jobId to SortOrder.ASC, PagesTable.sourceIndex to SortOrder.ASC)
                .groupBy({ it[PagesTable.jobId] }) { it }
        return QueueSnapshot(
            saved,
            saved.associate { job -> job.id to rows[job.id].orEmpty().map { downloadPage(it, checkNotNull(sources[job.id])) } },
            lastEventId(),
        )
    }

    override fun saveSession(session: SourceSession) = publicState.saveSession(session)

    override fun sessions(): List<SourceSession> = publicState.sessions()

    override fun endSessions(running: Set<String>) = publicState.endSessions(running)

    override fun saveIntervention(intervention: Intervention) = publicState.saveIntervention(intervention)

    override fun interventions(includeDismissed: Boolean): List<Intervention> = publicState.interventions(includeDismissed)

    override fun dismissFinishedInterventions() = publicState.dismissFinishedInterventions()

    private fun allJobs(): List<DownloadJob> =
        JobsTable
            .selectAll()
            .orderBy(JobsTable.createdAt to SortOrder.ASC, JobsTable.externalId to SortOrder.ASC)
            .map(::downloadJob)

    private fun lastEventId(): Long =
        QueueEventsTable
            .select(QueueEventsTable.id)
            .orderBy(QueueEventsTable.id to SortOrder.DESC)
            .limit(1)
            .firstOrNull()
            ?.get(QueueEventsTable.id)
            ?.toLong() ?: 0L

    private fun jobRow(id: String): ResultRow? = JobsTable.selectAll().where { JobsTable.externalId eq id }.singleOrNull()

    private fun pageRows(jobId: String): List<ResultRow> =
        PagesTable
            .selectAll()
            .where { PagesTable.jobId eq jobId }
            .orderBy(PagesTable.sourceIndex to SortOrder.ASC)
            .toList()

    private fun pageRow(
        jobId: String,
        pageId: String,
    ): ResultRow? = PagesTable.selectAll().where { (PagesTable.jobId eq jobId) and (PagesTable.externalId eq pageId) }.singleOrNull()

    private fun pages(
        jobId: String,
        sourceId: String,
    ): List<DownloadPage> = pageRows(jobId).map { downloadPage(it, sourceId) }

    private fun libraryEntry(libraryId: String): ResultRow? =
        ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.libraryId eq libraryId }.singleOrNull()

    /** Advances the revision of job [id] only while it still has [revision] and [status]. */
    private fun advance(
        id: String,
        revision: Long,
        status: JobStatus,
    ): Int =
        JobsTable.update({ (JobsTable.externalId eq id) and (JobsTable.revision eq revision) and (JobsTable.status eq status.name) }) {
            it[JobsTable.revision] = JobsTable.revision + 1L
        }

    /**
     * The key a job keeps: the one recorded at admission, which never changes; a job admitted without
     * one (before its work entered the library) takes the key of its chapter
     * on the next write that touches it.
     */
    private fun keyOf(prior: DownloadJob): String? = prior.chapterKey ?: chapterKey(prior.libraryId, prior.chapterId)

    /** The key of [chapterId] in the durable list of [libraryId], or null outside the library. */
    private fun chapterKey(
        libraryId: String?,
        chapterId: String,
    ): String? =
        libraryId?.let {
            ServerLibraryChaptersTable
                .selectAll()
                .where { (ServerLibraryChaptersTable.libraryId eq it) and (ServerLibraryChaptersTable.chapterId eq chapterId) }
                .singleOrNull()
                ?.get(ServerLibraryChaptersTable.chapterKey)
        }

    private fun activeJob(
        job: DownloadJob,
        matchKey: Boolean = false,
    ): ResultRow? =
        JobsTable
            .selectAll()
            .where {
                val identity =
                    (JobsTable.sourceId eq job.sourceId) and (JobsTable.mangaId eq job.mangaId) and
                        (JobsTable.chapterId eq job.chapterId)
                val key = job.chapterKey
                val sameChapter =
                    if (matchKey && key != null) {
                        identity or ((JobsTable.libraryId eq job.libraryId) and (JobsTable.chapterKey eq key))
                    } else {
                        identity
                    }
                sameChapter and (JobsTable.status notInList terminal.map { it.name })
            }.limit(1)
            .firstOrNull()

    private fun checkWorkAdmission(
        job: DownloadJob,
        libraryId: String?,
    ) {
        val entry =
            if (libraryId != null) {
                libraryEntry(libraryId) ?: throw QueueFailure("STALE_LIBRARY_BINDING")
            } else {
                (LibraryWorks.boundLibraryId(job.sourceId, job.mangaId) ?: LibraryWorks.aliasedLibraryId(job.sourceId, job.mangaId))
                    ?.let(::libraryEntry)
            }
        if (entry?.get(ServerLibraryEntriesTable.removalPending) == true) throw QueueFailure("LIBRARY_REMOVAL_PENDING")
    }

    private fun checkSourceAdmission(job: DownloadJob) {
        val barrier =
            SourceAdmissionBarriersTable.selectAll().where { SourceAdmissionBarriersTable.sourceId eq job.sourceId }.singleOrNull()
        if (barrier != null) {
            throw QueueFailure(
                if (SourceOperationKind.valueOf(barrier[SourceAdmissionBarriersTable.kind]) == SourceOperationKind.UNINSTALL) {
                    "SOURCE_UNINSTALL_IN_PROGRESS"
                } else {
                    "SOURCE_UPDATE_IN_PROGRESS"
                },
            )
        }
        val installed =
            SourceInstallationsTable.selectAll().where { SourceInstallationsTable.sourceId eq job.sourceId }.singleOrNull()
                ?: throw QueueFailure("SOURCE_NOT_INSTALLED")
        if (InstallationStatus.valueOf(installed[SourceInstallationsTable.status]) != InstallationStatus.READY) {
            throw QueueFailure("SOURCE_UNAVAILABLE")
        }
        if (job.sourceRevision != installed[SourceInstallationsTable.revision]) throw QueueFailure("STALE_SOURCE_REVISION")
    }

    private companion object {
        val terminal = JobStatus.entries.filter { it.terminal }
        val unfinishedStatuses = JobStatus.entries.filterNot { it.terminal }.map { it.name }
        val blockedResults = terminal + JobStatus.PAUSED
        val inFlightPages = listOf(PageStatus.ADMITTED, PageStatus.DOWNLOADING, PageStatus.WAITING_FOR_HUMAN).map { it.name }
        val completed = setOf(JobStatus.COMPLETED, JobStatus.COMPLETED_WITH_WARNING)
    }
}

internal fun storedReference(
    sourceId: String,
    id: String,
    json: String,
): SourceReference {
    val url =
        runCatching {
            JsonValues
                .parse(json)
                .field("url")
                .takeIf { it.isText() }
                ?.let(::scalar)
        }.getOrNull()
    return SourceReference(sourceId, id, json, url)
}

/** The download job stored in a `jobs` row. */
internal fun downloadJob(row: ResultRow): DownloadJob {
    val sourceId = row[JobsTable.sourceId]
    val chapterId = row[JobsTable.chapterId]
    return DownloadJob(
        row[JobsTable.externalId],
        sourceId,
        row[JobsTable.mangaId],
        chapterId,
        row[JobsTable.mangaTitle],
        row[JobsTable.chapterName],
        storedReference(sourceId, chapterId, row[JobsTable.referenceJson]),
        OutputOptions(
            row[JobsTable.saveCbz] == 1,
            row[JobsTable.splitTall] == 1,
            row[JobsTable.splitTarget],
            storedImageEncoding(row[JobsTable.imageFormat], row[JobsTable.imageQuality]),
            storedSourceFormats(row[JobsTable.imageSourceFormats]),
        ),
        JobStatus.valueOf(row[JobsTable.status]),
        row[JobsTable.createdAt],
        row[JobsTable.updatedAt],
        row[JobsTable.operationId],
        row[JobsTable.sessionId],
        row[JobsTable.interventionId],
        row[JobsTable.errorCode],
        row[JobsTable.warning],
        row[JobsTable.sourcePageCount],
        row[JobsTable.outputFileCount],
        row[JobsTable.revision],
        row[JobsTable.failures],
        row[JobsTable.nextAttemptAt],
        row[JobsTable.refreshPages] == 1,
        row[JobsTable.mangaSnapshotJson]?.let(CatalogJson::manga),
        row[JobsTable.sourceRevision],
        row[JobsTable.libraryId],
        row[JobsTable.chapterNumber],
        JobOrigin.valueOf(row[JobsTable.origin]),
        row[JobsTable.discoveryId],
        row[JobsTable.chapterKey],
    )
}

/** Writes every column of [job] into an insert or a whole-row update of `jobs`. */
internal fun writeJob(
    statement: UpdateBuilder<*>,
    job: DownloadJob,
) {
    statement[JobsTable.externalId] = job.id
    statement[JobsTable.sourceId] = job.sourceId
    statement[JobsTable.mangaId] = job.mangaId
    statement[JobsTable.chapterId] = job.chapterId
    statement[JobsTable.mangaTitle] = job.mangaTitle
    statement[JobsTable.chapterName] = job.chapterName
    statement[JobsTable.referenceJson] = job.chapterReference.json
    statement[JobsTable.saveCbz] = job.options.saveAsCbz.bit()
    statement[JobsTable.splitTall] = job.options.splitTallImages.bit()
    statement[JobsTable.splitTarget] = job.options.splitTargetHeightPx
    statement[JobsTable.imageFormat] = job.options.imageEncoding.storedFormat()
    statement[JobsTable.imageQuality] = job.options.imageEncoding.storedQuality()
    statement[JobsTable.imageSourceFormats] = sourceFormatsColumn(job.options.imageSourceFormats)
    statement[JobsTable.status] = job.status.name
    statement[JobsTable.createdAt] = job.createdAt
    statement[JobsTable.updatedAt] = job.updatedAt
    statement[JobsTable.operationId] = job.operationId
    statement[JobsTable.sessionId] = job.sessionId
    statement[JobsTable.interventionId] = job.interventionId
    statement[JobsTable.errorCode] = job.errorCode
    statement[JobsTable.warning] = job.warning
    statement[JobsTable.sourcePageCount] = job.sourcePageCount
    statement[JobsTable.outputFileCount] = job.outputFileCount
    statement[JobsTable.revision] = job.revision
    statement[JobsTable.failures] = job.failures
    statement[JobsTable.nextAttemptAt] = job.nextAttemptAt
    statement[JobsTable.refreshPages] = job.refreshPages.bit()
    statement[JobsTable.mangaSnapshotJson] = job.mangaSnapshot?.let(CatalogJson::encodeManga)
    statement[JobsTable.sourceRevision] = job.sourceRevision
    statement[JobsTable.libraryId] = job.libraryId
    statement[JobsTable.chapterNumber] = job.chapterNumber
    statement[JobsTable.origin] = job.origin.name
    statement[JobsTable.discoveryId] = job.discoveryId
    statement[JobsTable.chapterKey] = job.chapterKey
}

private fun downloadPage(
    row: ResultRow,
    sourceId: String,
): DownloadPage {
    val externalId = row[PagesTable.externalId]
    return DownloadPage(
        row[PagesTable.jobId],
        externalId,
        row[PagesTable.sourceIndex],
        storedReference(sourceId, externalId, row[PagesTable.referenceJson]),
        PageStatus.valueOf(row[PagesTable.status]),
        row[PagesTable.attempts],
        row[PagesTable.operationId],
        row[PagesTable.leaseOwner],
        row[PagesTable.leaseExpiresAt],
        row[PagesTable.fileName],
        row[PagesTable.contentType],
        row[PagesTable.bytes],
        row[PagesTable.checksum],
        row[PagesTable.errorCode],
        row[PagesTable.nextAttemptAt],
    )
}

/** Writes every column of [page] into an insert or a whole-row update of `pages`. */
internal fun writePage(
    statement: UpdateBuilder<*>,
    page: DownloadPage,
) {
    statement[PagesTable.jobId] = page.jobId
    statement[PagesTable.externalId] = page.id
    statement[PagesTable.sourceIndex] = page.index
    statement[PagesTable.referenceJson] = page.reference.json
    statement[PagesTable.status] = page.status.name
    statement[PagesTable.attempts] = page.attempts
    statement[PagesTable.operationId] = page.operationId
    statement[PagesTable.leaseOwner] = page.leaseOwner
    statement[PagesTable.leaseExpiresAt] = page.leaseExpiresAt
    statement[PagesTable.fileName] = page.fileName
    statement[PagesTable.contentType] = page.contentType
    statement[PagesTable.bytes] = page.bytes
    statement[PagesTable.checksum] = page.checksum
    statement[PagesTable.errorCode] = page.errorCode
    statement[PagesTable.nextAttemptAt] = page.nextAttemptAt
}
