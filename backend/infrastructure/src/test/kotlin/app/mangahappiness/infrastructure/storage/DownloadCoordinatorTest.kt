package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.LogFilter
import app.mangahappiness.application.models.LogLevel
import app.mangahappiness.application.models.LogOrigin
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.models.SourceIdentity
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.models.SourceWork
import app.mangahappiness.application.models.SourceWorkState
import app.mangahappiness.application.services.DownloadCoordinator
import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.application.services.ProcessingCoordinator
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaPage
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceFilter
import app.mangahappiness.domain.models.source.SourcePage
import app.mangahappiness.domain.models.source.SourcePreference
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.domain.models.source.session.SourceSession
import app.mangahappiness.infrastructure.logging.LogBuffer
import app.mangahappiness.infrastructure.logging.LogBufferAppender
import app.mangahappiness.infrastructure.logging.MdcWorkLog
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.slf4j.MDC
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@WithPersistence
class DownloadCoordinatorTest {
    @TempDir
    lateinit var directory: Path
    private var clock = 1000L
    private val repository by lazy {
        BusinessRepositories(
            PersistenceFixture(directory.resolve("queue.sqlite")).also { db ->
                listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
            },
        ) { clock }
    }
    private val files by lazy { LocalDownloadFiles(directory.resolve("staging")) }
    private val service by lazy {
        DownloadService(
            repository,
            repository,
            repository,
            {
                clock
            },
            retrySource = SourceService(
                runtime,
                repository,
                app.mangahappiness.infrastructure.storage
                    .MemoryTransientCatalog(),
                repository,
                library = repository,
                cacheSettings = repository,
            )::retrySource,
        )
    }
    private val runtime by lazy { ControlledRuntime(repository) }

    private fun coordinator(
        installations: SourceInstallationStore? = null,
        log: WorkLog = WorkLog.NONE,
        queue: QueueStore = repository,
    ) = DownloadCoordinator(
        queue,
        repository,
        runtime,
        SourceService(
            runtime,
            repository,
            app.mangahappiness.infrastructure.storage
                .MemoryTransientCatalog(),
            repository,
            {
                clock
            },
            library = repository,
            cacheSettings = repository,
            installations = installations,
        ),
        files,
        { clock },
        log = log,
    )

    private fun submit(
        source: String = "a",
        chapter: String = "chapter",
    ): DownloadJob {
        fun reference(id: String) = SourceReference(source, id, """{"sourceId":"$source","id":"$id"}""")
        return service
            .submit(
                Manga(reference("manga"), "Title"),
                listOf(Chapter(reference(chapter), "manga", chapter)),
                sourceRevision = "fixture-a",
            ).single()
    }

    private fun pump(
        coordinator: DownloadCoordinator,
        condition: () -> Boolean,
    ) {
        repeat(150) {
            coordinator.tick()
            if (condition()) return
            Thread.sleep(10)
        }
        fail<Unit>("Queue did not reach expected state")
    }

    @Test
    fun `existing downloads wait for the exact installed revision after runner cache loss`() {
        val job = submit()
        val installations = SourceRepositories(PersistenceFixture(directory.resolve("queue.sqlite")))
        coordinator(installations).use { worker ->
            repeat(3) { worker.tick() }
            assertEquals(JobStatus.QUEUED, repository.job(job.id)!!.status)
            assertEquals(0, runtime.metadataCalls)
            val source = installations.installation(job.sourceId)!!
            runtime.available = listOf(source.source.descriptor.copy(sourceRevision = "different-revision"))
            worker.tick()
            assertEquals(0, runtime.metadataCalls)
            runtime.available = listOf(source.source.descriptor.copy(sourceRevision = source.revision))
            pump(worker) { repository.job(job.id)!!.status == JobStatus.PROCESSING }
            assertEquals(1, runtime.metadataCalls)
        }
    }

    @Test
    fun `waiting source releases slots without failure budget and cancellation cannot be resumed by readiness`() {
        repository.saveSettings(DownloadSettings(maxSources = 1, maxPages = 1))
        val a = submit()
        runtime.waitSources += "a"
        coordinator().use { coordinator ->
            pump(coordinator) { repository.job(a.id)!!.status == JobStatus.WAITING_FOR_HUMAN }
            val b = submit("b")
            clock += 3_600_000
            pump(coordinator) { repository.job(b.id)!!.status == JobStatus.PROCESSING }
            assertEquals(0, repository.pages(a.id).single().attempts)
            assertNull(repository.pages(a.id).single().leaseOwner)
            assertEquals(1, runtime.begun.count { it.first.reference.sourceId == "a" })
            service.cancel(a.id)
            coordinator.tick()
            runtime.ready("a")
            repeat(3) { coordinator.tick() }
            assertEquals(JobStatus.CANCELLED, repository.job(a.id)!!.status)
            assertEquals(1, runtime.begun.count { it.first.reference.sourceId == "a" })
        }
    }

    @Test
    fun `lost browser requires explicit retry without spending ordinary failure budget`() {
        val job = submit()
        runtime.waitSources += "a"
        coordinator().use { coordinator ->
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.WAITING_FOR_HUMAN }
            runtime.loseBrowser("a")
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.FAILED }
            assertEquals("BROWSER_LOST", repository.job(job.id)!!.errorCode)
            assertEquals(0, repository.pages(job.id).single().attempts)
            val before = runtime.begun.size
            repeat(5) {
                clock += 10000
                coordinator.tick()
            }
            assertEquals(before, runtime.begun.size)
            service.retry(job.id)
            assertEquals(1, runtime.sessionRetries)
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.PROCESSING }
            assertEquals(0, repository.pages(job.id).single().attempts)
        }
    }

    @Test
    fun `an intervention lost with its runner generation fails explicitly and retry reopens the session`() {
        runtime.waitMetadata = true
        val job = submit()
        coordinator().use { coordinator ->
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.WAITING_FOR_HUMAN }
            // The runner restarted: its operations and opened sessions belong to the ended generation.
            runtime.works.clear()
            runtime.unopened = true
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.FAILED }
            assertEquals("BROWSER_LOST", repository.job(job.id)!!.errorCode)
            assertEquals(0, repository.job(job.id)!!.failures)
            runtime.waitMetadata = false
            service.retry(job.id)
            assertEquals(1, runtime.sourceRetries)
            assertEquals(0, runtime.sessionRetries)
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.PROCESSING }
        }
    }

    @Test
    fun `a session restored as lost by a restart does not hold queued work forever`() {
        val job = submit()
        // A restart restored the source's session as BROWSER_LOST and no job failed with it.
        runtime.lostSources += "a"
        coordinator().use { coordinator ->
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.PROCESSING }
        }
    }

    @Test
    fun `a cancelled job releases its waiting work once and passes never read the job history`() {
        val job = submit()
        runtime.waitSources += "a"
        // Each pass must stay proportional to the active queue, however long the history grows.
        val queue =
            object : QueueStore by repository {
                override fun jobs(): List<DownloadJob> = fail("A queue pass read the whole job history")
            }
        coordinator(queue = queue).use { coordinator ->
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.WAITING_FOR_HUMAN }
            val waiting = repository.pages(job.id).single()
            assertEquals(PageStatus.WAITING_FOR_HUMAN, waiting.status)
            assertEquals(emptyList<DownloadJob>(), repository.settledHoldingWork())
            service.cancel(job.id)
            assertEquals(listOf(job.id), repository.settledHoldingWork().map { it.id })
            coordinator.tick()
            assertTrue(waiting.operationId in runtime.cancelled)
            assertEquals(PageStatus.PENDING, repository.pages(job.id).single().status)
            assertNull(repository.pages(job.id).single().operationId)
            assertEquals(emptyList<DownloadJob>(), repository.settledHoldingWork())
            val cancellations = runtime.cancelled.size
            repeat(3) { coordinator.tick() }
            assertEquals(cancellations, runtime.cancelled.size)
        }
    }

    @Test
    fun `a failed job logs a warning with its source and job and leaves no context behind`() {
        runtime.waitMetadata = true
        val job = submit()
        val buffer = LogBuffer(4L * 1024 * 1024)
        LogBufferAppender.attach(buffer).use {
            coordinator(log = MdcWorkLog()).use { coordinator ->
                pump(coordinator) { repository.job(job.id)!!.status == JobStatus.WAITING_FOR_HUMAN }
                runtime.works.replaceAll { _, work ->
                    work.copy(state = SourceWorkState.FAILED, errorCode = "INTERVENTION_EXPIRED", retryable = true)
                }
                pump(coordinator) { repository.job(job.id)!!.status == JobStatus.FAILED }
            }
        }
        val record =
            buffer
                .page(LogFilter(text = "Download failed", context = mapOf("job" to setOf(job.id))), null, null, 10)
                .records
                .single()
        assertEquals(LogOrigin.BACKEND, record.origin)
        assertEquals(LogLevel.WARN, record.level)
        assertEquals(mapOf("job" to job.id, "source" to "a"), record.context)
        assertTrue(
            MDC
                .getCopyOfContextMap()
                .orEmpty()
                .keys
                .none { it.startsWith("ctx.") },
        )
    }

    @Test
    fun `expired metadata intervention fails without ordinary retries`() {
        runtime.waitMetadata = true
        val job = submit()
        coordinator().use { coordinator ->
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.WAITING_FOR_HUMAN }
            runtime.works.replaceAll {
                _,
                work,
                ->
                work.copy(state = SourceWorkState.FAILED, errorCode = "INTERVENTION_EXPIRED", retryable = true)
            }
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.FAILED }
            assertEquals(0, repository.job(job.id)!!.failures)
            assertTrue(repository.pages(job.id).isEmpty())
            repeat(3) {
                clock += 10000
                coordinator.tick()
            }
            assertEquals(1, runtime.metadataCalls)
            runtime.waitMetadata = false
            service.retry(job.id)
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.PROCESSING }
        }
    }

    @Test
    fun `a download names why its verification ended instead of reading as cancelled`() {
        val ends =
            listOf(
                Triple("BROWSER_FAILED", "INTERVENTION_REQUIRED", "BROWSER_FAILED"),
                Triple("BROWSER_FAILED", "INVALID_RESPONSE", "INVALID_RESPONSE"),
                Triple("SERVER_BLOCKED", "SERVER_BLOCKED", "SERVER_BLOCKED"),
                Triple("CANCELLED", "CANCELLED", "CANCELLED"),
                Triple("NO_LONGER_NEEDED", "CANCELLED", "CANCELLED"),
            )
        coordinator().use { coordinator ->
            for ((index, end) in ends.withIndex()) {
                val (endReason, failure, expected) = end
                runtime.waitSources += "a"
                val job = submit(chapter = "ended-$index")
                pump(coordinator) { repository.job(job.id)!!.status == JobStatus.WAITING_FOR_HUMAN }
                val updated = clock + index
                runtime.interventions =
                    listOf(
                        Intervention(
                            "intervention",
                            "a",
                            "a",
                            "CANCELLED",
                            "CHALLENGE",
                            emptyList(),
                            index + 1L,
                            updated,
                            endReason = endReason,
                        ),
                    )
                runtime.works.replaceAll { _, work ->
                    if (work.state == SourceWorkState.WAITING) work.copy(state = SourceWorkState.FAILED, errorCode = failure) else work
                }
                pump(coordinator) { repository.job(job.id)!!.status == JobStatus.FAILED }
                assertEquals(expected, repository.job(job.id)!!.errorCode, endReason)
            }
        }
    }

    @Test
    fun `ready image is readmitted with original operation and pause remains explicit`() {
        val job = submit()
        runtime.waitSources += "a"
        coordinator().use { coordinator ->
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.WAITING_FOR_HUMAN }
            val operation = repository.pages(job.id).single().operationId
            runtime.ready("a")
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.PROCESSING }
            assertEquals(operation, repository.pages(job.id).single().operationId)
            assertEquals(1, runtime.begun.size)
            assertEquals(0, repository.pages(job.id).single().attempts)
        }
        val paused = submit(chapter = "paused")
        service.pause(paused.id)
        coordinator().use { coordinator ->
            repeat(3) { coordinator.tick() }
            assertEquals(JobStatus.PAUSED, repository.job(paused.id)!!.status)
            service.resume(paused.id)
            pump(coordinator) { repository.job(paused.id)!!.status == JobStatus.PROCESSING }
        }
    }

    @Test
    fun `transient page failures use bounded retries with new operations and capacity does not spend the budget`() {
        val job = submit()
        runtime.capacityFailures = 2
        runtime.imageFailure = { throw SourceFailure("HTTP_ERROR", true) }
        coordinator().use { coordinator ->
            repeat(3) {
                coordinator.tick()
                clock += 2000
            }
            assertEquals(0, repository.pages(job.id).single().attempts)
            pump(coordinator) {
                clock += 10_000
                repository.job(job.id)!!.status == JobStatus.FAILED
            }
            assertEquals(3, repository.pages(job.id).single().attempts)
            assertEquals(
                3,
                runtime.begun
                    .map { it.second }
                    .distinct()
                    .size,
            )
            val before = runtime.begun.size
            repeat(3) {
                clock += 10_000
                coordinator.tick()
            }
            assertEquals(before, runtime.begun.size)
            runtime.imageFailure = {}
            service.retry(job.id)
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.PROCESSING }
            assertEquals(0, repository.pages(job.id).single().attempts)
        }
    }

    @Test
    fun `a wait imposed by the site postpones the chapter, across a restart, while other sources go on`() {
        val until = clock + 6 * 60 * 60 * 1000L
        val job = submit()
        runtime.metadataFailure = { chapter ->
            if (chapter.reference.sourceId == "a") throw SourceFailure("SOURCE_LIMITED", pausedUntil = until)
        }
        coordinator().use { coordinator ->
            pump(coordinator) { repository.job(job.id)!!.errorCode == "SOURCE_LIMITED" }
            val waiting = repository.job(job.id)!!
            assertEquals(JobStatus.QUEUED, waiting.status)
            assertEquals(until to 1, waiting.nextAttemptAt to waiting.failures)
            val other = submit("b")
            pump(coordinator) { repository.job(other.id)!!.status == JobStatus.PROCESSING }
            // Pausing and resuming keep the time and its reason.
            service.pause(job.id)
            service.resume(job.id)
            assertEquals("SOURCE_LIMITED" to until, repository.job(job.id)!!.let { it.errorCode to it.nextAttemptAt })
        }
        val calls = runtime.metadataCalls
        coordinator().use { coordinator ->
            repeat(3) { coordinator.tick() }
            assertEquals(until, repository.job(job.id)!!.nextAttemptAt)
            assertEquals(calls, runtime.metadataCalls)
            runtime.metadataFailure = {}
            clock = until + 1
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.PROCESSING }
        }
    }

    @Test
    fun `the third wait fails the chapter, and a person may try before the time`() {
        val job = submit()
        runtime.metadataFailure = { throw SourceFailure("SOURCE_LIMITED", pausedUntil = clock + 60_000) }
        coordinator().use { coordinator ->
            pump(coordinator) { repository.job(job.id)!!.failures == 1 }
            val calls = runtime.metadataCalls
            service.retry(job.id)
            assertEquals(0L to null, repository.job(job.id)!!.let { it.nextAttemptAt to it.errorCode })
            pump(coordinator) { runtime.metadataCalls == calls + 1 }
            pump(coordinator) {
                clock += 61_000
                repository.job(job.id)!!.status == JobStatus.FAILED
            }
            assertEquals("SOURCE_LIMITED", repository.job(job.id)!!.errorCode)
            assertEquals(calls + 3, runtime.metadataCalls)
            // Without a time there is nothing to wait for.
            runtime.metadataFailure = { throw SourceFailure("SOURCE_LIMITED") }
            service.retry(job.id)
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.FAILED }
            assertEquals(1, repository.job(job.id)!!.failures)
        }
    }

    @Test
    fun `pages that meet the same wait spend one attempt of the chapter and are resolved again after it`() {
        val until = clock + 60_000
        val job = submit()
        runtime.pageCount = 3
        runtime.imageFailure = { page -> if (page.index > 0) throw SourceFailure("SOURCE_LIMITED", pausedUntil = until) }
        coordinator().use { coordinator ->
            pump(coordinator) { repository.pages(job.id).count { it.errorCode == "SOURCE_LIMITED" } == 2 }
            repeat(3) { coordinator.tick() }
            val waiting = repository.job(job.id)!!
            assertEquals(JobStatus.QUEUED, waiting.status)
            assertEquals(until to 1, waiting.nextAttemptAt to waiting.failures)
            assertTrue(repository.pages(job.id).all { it.attempts == 0 || it.status == PageStatus.COMPLETE })
            runtime.imageFailure = {}
            clock = until + 1
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.PROCESSING }
            assertEquals(2, runtime.metadataCalls)
            assertEquals(1, runtime.begun.count { it.first.index == 0 })
        }
    }

    @Test
    fun `expired opaque references refresh the same logical page without redownloading complete pages`() {
        val job = submit()
        runtime.pageCount = 2
        val expired = AtomicBoolean(false)
        runtime.imageFailure = { page ->
            if (page.index == 1 && expired.compareAndSet(false, true)) throw SourceFailure("OPERATION_RESULT_EXPIRED")
        }
        coordinator().use { coordinator ->
            pump(coordinator) {
                clock += 100
                repository.job(job.id)!!.status == JobStatus.PROCESSING
            }
            assertEquals(2, runtime.metadataCalls)
            assertEquals(1, runtime.begun.count { it.first.index == 0 })
            assertEquals(2, runtime.begun.count { it.first.index == 1 })
            assertTrue(repository.pages(job.id).all { files.verify(it) })
        }
    }

    @Test
    fun `a chapter whose pages keep expiring opens at most three times, however many pages it has`() {
        val job = submit()
        runtime.pageCount = 12
        // As a site that gives the address of one page at a time: one page of each opening arrives.
        var served = 0
        runtime.imageFailure = { page ->
            if (page.index > served) throw SourceFailure("OPERATION_RESULT_EXPIRED")
            served = maxOf(served, runtime.metadataCalls)
        }
        coordinator().use { coordinator ->
            pump(coordinator) {
                clock += 5_000
                repository.job(job.id)!!.status == JobStatus.FAILED
            }
            assertEquals(3, runtime.metadataCalls)
            assertEquals("OPERATION_RESULT_EXPIRED", repository.job(job.id)!!.errorCode)
            runtime.imageFailure = {}
            service.retry(job.id)
            pump(coordinator) {
                clock += 5_000
                repository.job(job.id)!!.status == JobStatus.PROCESSING
            }
            assertEquals(4, runtime.metadataCalls)
        }
    }

    @Test
    fun `restart discards partials ignores old leases and reuses checksummed complete bytes`() {
        val job = submit()
        runtime.pageCount = 2
        val reference = SourceReference("a", "chapter:0", "{}")
        val complete = DownloadPage(job.id, reference.id, 0, reference, operationId = "old-complete")
        val stored = files.receive(complete, image()) { false }
        val second =
            DownloadPage(
                job.id,
                "chapter:1",
                1,
                reference.copy(id = "chapter:1"),
                status = PageStatus.DOWNLOADING,
                operationId = "old-partial",
                leaseOwner = "dead-process",
                leaseExpiresAt = Long.MAX_VALUE,
            )
        repository.replacePages(
            job.id,
            listOf(
                complete.copy(
                    status = PageStatus.COMPLETE,
                    fileName = stored.fileName,
                    bytes = stored.bytes,
                    checksum = stored.checksum,
                    contentType = stored.contentType,
                ),
                second,
            ),
        )
        repository.updateJob(repository.job(job.id)!!.copy(status = JobStatus.DOWNLOADING, sourcePageCount = 2))
        val partial = directory.resolve("staging/${job.id}/interrupted.png.part")
        Files.writeString(partial, "partial")
        coordinator().use { coordinator ->
            pump(coordinator) { repository.job(job.id)!!.status == JobStatus.PROCESSING }
            assertFalse(Files.exists(partial))
            assertEquals(listOf(1), runtime.begun.map { it.first.index })
            assertTrue("old-partial" in runtime.cancelled)
            assertEquals(stored.checksum, repository.pages(job.id).first().checksum)
        }
    }

    @Test
    fun `pause closes an in flight stream releases its lease and never promotes the partial`() {
        val job = submit()
        val entered = CountDownLatch(1)
        val released = CountDownLatch(1)
        val closed = AtomicBoolean(false)
        runtime.imageFactory = {
            SourceImage(
                "image/png",
                null,
                object : ByteArrayInputStream(png()) {
                    override fun read(
                        bytes: ByteArray,
                        off: Int,
                        len: Int,
                    ): Int {
                        entered.countDown()
                        try {
                            released.await()
                        } catch (_: InterruptedException) {
                            throw IOException("interrupted")
                        }
                        if (closed.get()) throw IOException("closed")
                        return super.read(bytes, off, len)
                    }

                    override fun close() {
                        closed.set(true)
                        released.countDown()
                        super.close()
                    }
                },
            )
        }
        coordinator().use { coordinator ->
            coordinator.tick()
            coordinator.tick()
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            service.pause(job.id)
            coordinator.tick()
            assertTrue(closed.get())
            assertEquals(JobStatus.PAUSED, repository.job(job.id)!!.status)
            assertEquals(PageStatus.PENDING, repository.pages(job.id).single().status)
            assertNull(repository.pages(job.id).single().leaseOwner)
            assertNull(repository.pages(job.id).single().fileName)
        }
    }

    @Test
    fun `expired leases and non replayable streams require a new attempt operation`() {
        val job = submit()
        runtime.holdImages = true
        coordinator().use { coordinator ->
            coordinator.tick()
            coordinator.tick()
            val old = repository.pages(job.id).single().operationId!!
            clock += 120_001
            coordinator.tick()
            assertTrue(old in runtime.cancelled)
            assertEquals(1, repository.pages(job.id).single().attempts)
            runtime.holdImages = false
            val once = AtomicBoolean(false)
            runtime.imageFailure = { if (once.compareAndSet(false, true)) throw SourceFailure("STREAM_NOT_REPLAYABLE") }
            clock += 10_000
            pump(coordinator) {
                clock += 100
                repository.job(job.id)!!.status == JobStatus.PROCESSING
            }
            assertEquals(
                3,
                runtime.begun
                    .map { it.second }
                    .distinct()
                    .size,
            )
            assertEquals(2, repository.pages(job.id).single().attempts)
        }
    }

    @Test
    fun `downloader resumes original human operation then processing produces a complete ordered CBZ`() {
        repository.saveSettings(DownloadSettings(splitTargetHeightPx = 50))
        val job = submit()
        runtime.pageCount = 2
        runtime.waitSources += "a"
        runtime.imageFactory = {
            val bytes = TestImages.png(20, 120)
            SourceImage("image/png", bytes.size.toLong(), ByteArrayInputStream(bytes))
        }
        coordinator().use { downloader ->
            val processor = LocalChapterProcessor(directory.resolve("downloads"), files, testTransformer(), testWriter())
            ProcessingCoordinator(repository, processor).use { processing ->
                pump(downloader) { repository.job(job.id)!!.status == JobStatus.WAITING_FOR_HUMAN }
                runtime.ready("a")
                repeat(200) {
                    downloader.tick()
                    processing.tick()
                    if (!repository.job(job.id)!!.status.terminal) Thread.sleep(10)
                }
            }
        }
        val completed = repository.job(job.id)!!
        assertEquals(JobStatus.COMPLETED, completed.status)
        assertEquals(2, completed.sourcePageCount)
        assertEquals(6, completed.outputFileCount)
        // The completion registered the downloaded chapter of the job's id, in the same transaction.
        val downloaded = checkNotNull(repository.downloaded(job.id))
        assertEquals(6, downloaded.fileCount)
        assertTrue(downloaded.bytes > 0)
        java.util.zip.ZipFile(directory.resolve("downloads").resolve(downloaded.relativePath).toFile()).use { zip ->
            val names =
                zip
                    .entries()
                    .asSequence()
                    .map { it.name }
                    .toList()
            assertEquals(8, names.size)
            assertEquals(names.dropLast(2).sorted(), names.dropLast(2))
            assertEquals(listOf("ComicInfo.xml", "manifest.json"), names.takeLast(2))
        }
    }

    private class ControlledRuntime(
        private val queue: BusinessRepositories,
    ) : SourceRuntime {
        val waitSources = mutableSetOf<String>()
        val lostSources = mutableSetOf<String>()
        var sessionRetries = 0
        var sourceRetries = 0

        /** After a restart the runner lists no session until a source runs again. */
        var unopened = false

        override fun retrySource(sourceId: String): SourceSession {
            sourceRetries++
            unopened = false
            lostSources -= sourceId
            waitSources -= sourceId
            return SourceSession(sourceId, sourceId, 1, 4, "UNVALIDATED")
        }

        fun loseBrowser(source: String) {
            lostSources += source
            works.replaceAll { _, work ->
                if (work.sessionId == source) work.copy(state = SourceWorkState.LOST) else work
            }
        }

        override fun retrySession(
            sessionId: String,
            expectedGeneration: Long,
        ): SourceSession {
            assertEquals(1L, expectedGeneration)
            sessionRetries++
            lostSources -= sessionId
            waitSources -= sessionId
            return SourceSession(sessionId, sessionId, 1, 4, "UNVALIDATED")
        }

        val begun = CopyOnWriteArrayList<Pair<SourcePage, String>>()
        val cancelled = CopyOnWriteArrayList<String>()
        val works = ConcurrentHashMap<String, SourceWork>()
        val metadata = ConcurrentHashMap<String, Chapter>()
        var pageCount = 1
        var holdImages = false
        var metadataCalls = 0
        var waitMetadata = false
        var capacityFailures = 0
        var imageFailure: (SourcePage) -> Unit = {}
        var metadataFailure: (Chapter) -> Unit = {}
        var imageFactory: () -> SourceImage = { image() }

        override fun beginPages(
            chapter: Chapter,
            operationId: String,
        ): SourceWork {
            assertEquals(
                operationId,
                queue
                    .jobs()
                    .first {
                        it.chapterId == chapter.reference.id && it.sourceId == chapter.reference.sourceId
                    }.operationId,
            )
            metadataCalls++
            metadataFailure(chapter)
            metadata[operationId] = chapter
            return SourceWork(
                operationId,
                if (waitMetadata) SourceWorkState.WAITING else SourceWorkState.COMPLETE,
                chapter.reference.sourceId,
                1,
            ).also {
                works[operationId] =
                    it
            }
        }

        override fun pages(operationId: String): List<SourcePage> {
            check(
                org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
                    .currentOrNull() == null,
            )
            val chapter = metadata.getValue(operationId)
            return (0 until pageCount).map { index ->
                val id = "${chapter.reference.id}:$index"
                SourcePage(
                    SourceReference(chapter.reference.sourceId, id, """{"id":"$id","version":$metadataCalls}"""),
                    chapter.reference.id,
                    index,
                )
            }
        }

        override fun beginImage(
            page: SourcePage,
            operationId: String,
            sessionId: String?,
            generation: Long?,
        ): SourceWork {
            assertTrue(
                queue
                    .snapshot()
                    .pages.values
                    .flatten()
                    .any { it.operationId == operationId && it.leaseOwner != null },
            )
            if (capacityFailures-- > 0) throw SourceFailure("CAPACITY_EXCEEDED", true)
            begun += page to operationId
            return SourceWork(
                operationId,
                if (page.reference.sourceId in
                    waitSources
                ) {
                    SourceWorkState.WAITING
                } else if (holdImages) {
                    SourceWorkState.RUNNING
                } else {
                    SourceWorkState.IMAGE_READY
                },
                page.reference.sourceId,
                1,
                interventionId = "intervention",
            ).also { works[operationId] = it }
        }

        override fun work(operationId: String): SourceWork = works[operationId] ?: SourceWork(operationId, SourceWorkState.LOST, "", 1)

        override fun image(operationId: String): SourceImage {
            check(
                org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
                    .currentOrNull() == null,
            )
            imageFailure(begun.first { it.second == operationId }.first)
            return imageFactory()
        }

        fun ready(source: String) {
            waitSources -= source
            works.replaceAll { _, work ->
                if (work.sessionId == source &&
                    work.state == SourceWorkState.WAITING
                ) {
                    work.copy(state = SourceWorkState.IMAGE_READY)
                } else {
                    work
                }
            }
        }

        override fun cancel(operationId: String) {
            cancelled += operationId
            works.computeIfPresent(operationId) { _, work -> work.copy(state = SourceWorkState.CANCELLED) }
        }

        var interventions = emptyList<Intervention>()

        override fun state() =
            RuntimeState(
                (if (unopened) emptyList() else queue.jobs().map { it.sourceId }.distinct()).map {
                    SourceSession(
                        it,
                        it,
                        1,
                        when {
                            it in lostSources -> 3L
                            sessionRetries > 0 -> 5L
                            it in waitSources -> 2L
                            else -> 1L
                        },
                        if (it in lostSources) {
                            "BROWSER_LOST"
                        } else if (it in waitSources &&
                            works.values.any { w -> w.sessionId == it && w.state == SourceWorkState.WAITING }
                        ) {
                            "WAITING_FOR_HUMAN"
                        } else {
                            "ACTIVE"
                        },
                    )
                },
                interventions,
            )

        var available: List<SourceDescriptor> = emptyList()

        override fun sources(): List<SourceDescriptor> = available

        override fun search(
            sourceId: String,
            page: Int,
            query: String,
            filters: Map<String, Any?>,
        ): MangaPage = error("unused")

        override fun details(reference: SourceReference): MangaDetails = error("unused")

        override fun filters(sourceId: String): List<SourceFilter> = emptyList()

        override fun preferences(sourceId: String): List<SourcePreference> = emptyList()

        override fun savePreferences(
            sourceId: String,
            values: Map<String, Any?>,
        ) = values

        override fun configure(
            sessionId: String,
            expectedGeneration: Long,
            identity: SourceIdentity,
        ): SourceSession = error("unused")
    }

    companion object {
        fun png(): ByteArray = TestImages.png(8, 12)

        fun image(): SourceImage = png().let { SourceImage("image/png", it.size.toLong(), ByteArrayInputStream(it)) }
    }
}
