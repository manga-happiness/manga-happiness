package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.QueueFailure
import app.mangahappiness.application.models.LanguagePreference
import app.mangahappiness.application.stores.LanguagePreferenceStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.domain.models.source.session.SourceSession
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceJobCleanupTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceOperationsTable
import org.jetbrains.exposed.v1.jdbc.insert
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.Executors

@WithPersistence
class SqliteRepositoriesTest {
    @Test
    fun `each user's language survives reopen independently from download settings and other users`() {
        val path = directory.resolve("language.sqlite")
        val open = {
            PersistenceFixture(path).also { db ->
                listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
            }
        }
        val database = open()
        val repository = BusinessRepositories(database)
        repository.saveSettings(DownloadSettings(maxSources = 3, saveAsCbz = false))
        val savedJob = repository.submit(job())
        val users = database.bean<UserStore>()
        users.create(user("11111111-1111-1111-1111-111111111111", "ana"), "hash")
        users.create(user("22222222-2222-2222-2222-222222222222", "bia"), "hash")
        val reopened = open()
        val migrated = BusinessRepositories(reopened)
        val languages = reopened.bean<LanguagePreferenceStore>()
        assertEquals("auto", languages.language("11111111-1111-1111-1111-111111111111").language)
        assertEquals("auto", languages.language("22222222-2222-2222-2222-222222222222").language)
        languages.saveLanguage("22222222-2222-2222-2222-222222222222", LanguagePreference("pt-br"))
        for (language in listOf("pt-br", "en-us", "auto")) {
            languages.saveLanguage("11111111-1111-1111-1111-111111111111", LanguagePreference(language))
            val again = open().bean<LanguagePreferenceStore>()
            assertEquals(language, again.language("11111111-1111-1111-1111-111111111111").language)
            assertEquals("pt-br", again.language("22222222-2222-2222-2222-222222222222").language)
        }
        assertEquals(3, migrated.settings().maxSources)
        assertEquals(false, migrated.settings().saveAsCbz)
        assertEquals(savedJob, migrated.job(savedJob.id))
        for (invalid in listOf("es-es", "", "PT-BR")) {
            assertThrows(IllegalArgumentException::class.java) { LanguagePreference(invalid) }
        }
    }

    private fun user(
        id: String,
        name: String,
    ) = User(id, Username.parse(name), UserRole.READER, false, 1, 1, 1)

    @TempDir
    lateinit var directory: Path

    private fun reference(id: String) =
        SourceReference("pt.toonlivre", id, """{"sourceId":"pt.toonlivre","id":"$id","metadata":{"upstreamId":"9007199254740993"}}""")

    private fun job(id: String = "job-1") =
        DownloadJob(
            id,
            "pt.toonlivre",
            "9007199254740993",
            "chapter-1",
            "Title",
            "1",
            reference("chapter-1"),
            DownloadSettings().outputOptions(),
            createdAt = 1000,
            updatedAt = 1000,
            sourceRevision = "fixture-a",
            chapterNumber = "1",
        )

    @Test
    fun `finished jobs leave the history with their pages while their downloaded chapters stay`() {
        val path = directory.resolve("history.sqlite")
        val database = PersistenceFixture(path).also { db -> db.installFixtureSource("pt.toonlivre") }
        val repository = BusinessRepositories(database, clock = { 5000 })
        val active = repository.submit(job("active"))
        val completed = repository.submit(job("done").copy(chapterId = "chapter-2", chapterReference = reference("chapter-2")))
        assertTrue(repository.updateJob(completed.copy(status = JobStatus.COMPLETED, outputFileCount = 4)))
        val downloaded = repository.downloadedBy(checkNotNull(repository.job("done")))
        repository.replacePages("active", listOf(DownloadPage("active", "p0", 0, reference("p0"))))
        val cursor = repository.cursor()

        assertEquals("INVALID_STATE", assertThrows(QueueFailure::class.java) { repository.deleteJob("active") }.code)
        assertEquals("JOB_NOT_FOUND", assertThrows(QueueFailure::class.java) { repository.deleteJob("missing") }.code)
        repository.deleteJob("done")
        assertNull(repository.job("done"))
        assertEquals(downloaded, repository.downloaded("done"))
        assertEquals(listOf("job" to "done"), repository.events(cursor).map { it.kind to it.jobId })
        assertEquals(listOf("active"), repository.jobs().map { it.id })
        assertEquals(1, repository.pages("active").size)
        assertEquals(active.id, repository.unfinished().single().id)
    }

    @Test
    fun `redo replaces a failed or cancelled job in one transaction and keeps an active one of the chapter`() {
        val database = PersistenceFixture(directory.resolve("redo.sqlite")).also { db -> db.installFixtureSource("pt.toonlivre") }
        val repository = BusinessRepositories(database)
        val failed = repository.submit(job("failed"))
        assertTrue(repository.updateJob(failed.copy(status = JobStatus.FAILED, errorCode = "SOURCE_FAILED")))
        val stored = checkNotNull(repository.job("failed"))

        // A stale revision or a job that is not failed nor cancelled changes nothing.
        assertEquals("STALE_JOB", assertThrows(QueueFailure::class.java) { repository.redo(failed, job("again")) }.code)
        val redone = repository.redo(stored, job("again"))
        assertEquals("again", redone.id)
        assertEquals(JobStatus.QUEUED, redone.status)
        assertNull(repository.job("failed"))
        assertEquals(listOf("again"), repository.jobs().map { it.id })

        // An active job of the same chapter is returned and the cancelled one stays.
        val cancelled = repository.submit(job("cancelled").copy(chapterId = "chapter-3", chapterReference = reference("chapter-3")))
        assertTrue(repository.updateJob(cancelled.copy(status = JobStatus.CANCELLED)))
        val active = repository.submit(job("active-3").copy(chapterId = "chapter-3", chapterReference = reference("chapter-3")))
        val kept =
            repository.redo(
                checkNotNull(repository.job("cancelled")),
                job("third").copy(chapterId = "chapter-3", chapterReference = reference("chapter-3")),
            )
        assertEquals(active.id, kept.id)
        assertNotNull(repository.job("cancelled"))
        assertNull(repository.job("third"))
        assertEquals("INVALID_STATE", assertThrows(QueueFailure::class.java) { repository.redo(active, job("fourth")) }.code)

        // The admission checks run again: a source updated to another revision refuses it.
        val stale = repository.submit(job("stale").copy(chapterId = "chapter-4", chapterReference = reference("chapter-4")))
        assertTrue(repository.updateJob(stale.copy(status = JobStatus.FAILED)))
        val refused =
            assertThrows(QueueFailure::class.java) {
                repository.redo(
                    checkNotNull(repository.job("stale")),
                    job("fifth").copy(chapterId = "chapter-4", chapterReference = reference("chapter-4"), sourceRevision = "older"),
                )
            }
        assertEquals("STALE_SOURCE_REVISION", refused.code)
        assertNotNull(repository.job("stale"))
    }

    @Test
    fun `clearing the history deletes every finished job but those an uninstallation still has to clean`() {
        val database = PersistenceFixture(directory.resolve("clear.sqlite")).also { db -> db.installFixtureSource("pt.toonlivre") }
        val repository = BusinessRepositories(database)
        val ids = listOf("done", "failed", "cancelled", "pending", "settled")
        ids.forEachIndexed { index, id ->
            val submitted = repository.submit(job(id).copy(chapterId = "chapter-$index", chapterReference = reference("chapter-$index")))
            val status =
                when (id) {
                    "done" -> JobStatus.COMPLETED
                    "failed" -> JobStatus.FAILED
                    else -> JobStatus.CANCELLED
                }
            assertTrue(repository.updateJob(submitted.copy(status = status)))
        }
        val queued = repository.submit(job("queued").copy(chapterId = "chapter-9", chapterReference = reference("chapter-9")))
        database.write {
            SourceOperationsTable.insert {
                it[externalId] = "uninstall"
                it[kind] = "UNINSTALL"
                it[sourceId] = "pt.toonlivre"
                it[phase] = "SUCCEEDED"
                it[revision] = 1
                it[createdAt] = 1
                it[updatedAt] = 1
                it[cancelRequested] = 0
            }
            listOf("pending" to 0, "settled" to 1).forEach { (job, complete) ->
                SourceJobCleanupTable.insert {
                    it[operationId] = "uninstall"
                    it[jobId] = job
                    it[cancelledRevision] = 2
                    it[SourceJobCleanupTable.complete] = complete
                }
            }
        }
        assertEquals("JOB_CLEANUP_PENDING", assertThrows(QueueFailure::class.java) { repository.deleteJob("pending") }.code)
        assertEquals(4, repository.clearHistory())
        assertEquals(listOf("pending", "queued"), repository.jobs().map { it.id }.sorted())
        assertEquals(queued, repository.job("queued"))
        assertEquals(0, repository.clearHistory())
    }

    @Test
    fun `empty database initializes once and stores each false output preference across reopen`() {
        val path = directory.resolve("business.sqlite")
        val first =
            BusinessRepositories(
                PersistenceFixture(path).also { db ->
                    listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
                },
            )
        assertEquals(DownloadSettings(), first.settings())
        for (cbz in listOf(false, true)) {
            for (split in listOf(false, true)) {
                val settings =
                    DownloadSettings(maxSources = 3, maxPages = 5, splitTargetHeightPx = 2048, saveAsCbz = cbz, splitTallImages = split)
                first.saveSettings(settings)
                assertEquals(
                    settings,
                    BusinessRepositories(
                        PersistenceFixture(path).also { db ->
                            listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
                        },
                    ).settings(),
                )
            }
        }
        first.savePreferences("pt.toonlivre", mapOf("alternativeTitlePref" to false))
        assertEquals(
            false,
            BusinessRepositories(
                PersistenceFixture(path).also { db ->
                    listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
                },
            ).preferences("pt.toonlivre")["alternativeTitlePref"],
        )
        assertThrows(IllegalArgumentException::class.java) { DownloadSettings(maxPages = 0) }
    }

    @Test
    fun `references sessions leases and completed page metadata survive without cookies in business tables`() {
        val path = directory.resolve("business.sqlite")
        val database =
            PersistenceFixture(path).also { db ->
                listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
            }
        val first = BusinessRepositories(database)
        val manga = Manga(reference("9007199254740993"), "Title", genres = listOf("Action"))
        first.saveManga(manga)
        val job = first.submit(job())
        val page =
            DownloadPage(
                job.id,
                "chapter-1:0",
                0,
                reference("chapter-1:0"),
                status = PageStatus.COMPLETE,
                attempts = 2,
                operationId = "op-1",
                leaseOwner = "owner",
                leaseExpiresAt = 2000,
                fileName = "000001.webp",
                contentType = "image/webp",
                bytes = 42,
                checksum = "checksum",
            )
        first.replacePages(job.id, listOf(page))
        first.saveSession(SourceSession("runtime-session", "pt.toonlivre", 4, 8, "UNVALIDATED"))
        first.saveIntervention(
            Intervention(
                "intervention",
                "runtime-session",
                "pt.toonlivre",
                "WAITING_FOR_HUMAN",
                "READER_VERIFICATION_REQUIRED",
                listOf("op-1"),
                1,
                1000,
            ),
        )
        val restored =
            BusinessRepositories(
                PersistenceFixture(path).also { db ->
                    listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
                },
            )
        assertEquals(manga, restored.manga("pt.toonlivre", "9007199254740993"))
        assertEquals(job, restored.job(job.id))
        assertEquals(page, restored.pages(job.id).single())
        assertEquals(4, restored.sessions().single().generation)
        assertEquals(listOf("op-1"), restored.interventions().single().operationIds)
        assertFalse(Regex("cookie_jar|user_agent|browser_profile", RegexOption.IGNORE_CASE).containsMatchIn(database.persistedBytes()))
    }

    @Test
    fun `concurrent duplicate submissions produce one durable admission and stale updates cannot resume a paused job`() {
        val database =
            PersistenceFixture(directory.resolve("business.sqlite")).also { db ->
                listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
            }
        val repository = BusinessRepositories(database)
        Executors.newFixedThreadPool(4).use { threads ->
            val peer = BusinessRepositories(PersistenceFixture(directory.resolve("business.sqlite")))
            val submitted =
                (1..8)
                    .map { number ->
                        val writer = if (number % 2 == 0) repository else peer
                        threads.submit<DownloadJob> { writer.submit(job("job-$number")) }
                    }.map { it.get() }
            assertEquals(1, submitted.map { it.id }.distinct().size)
        }
        val original = repository.jobs().single()
        assertTrue(repository.updateJob(original.copy(status = JobStatus.PAUSED)))
        assertFalse(repository.updateJob(original.copy(status = JobStatus.DOWNLOADING)))
        assertEquals(JobStatus.PAUSED, repository.job(original.id)!!.status)
        assertEquals(original.id, repository.submit(job("duplicate")).id)
        val snapshot = repository.snapshot()
        assertEquals(repository.cursor(), snapshot.cursor)
        assertEquals(JobStatus.PAUSED, snapshot.jobs.single().status)
        assertTrue(repository.events().isNotEmpty())
    }

    @Test
    fun `a rejected event rolls back the preceding job update`() {
        val database =
            PersistenceFixture(
                directory.resolve("rollback.sqlite"),
                migrationLocations = listOf("classpath:db/migration", "classpath:db/rollback-event"),
            ).also { it.installFixtureSource("pt.toonlivre") }
        val queue = BusinessRepositories(database)
        val admitted = queue.submit(job())
        val cursor = queue.cursor()
        val peer =
            BusinessRepositories(
                PersistenceFixture(
                    directory.resolve("rollback.sqlite"),
                    migrationLocations = listOf("classpath:db/migration", "classpath:db/rollback-event"),
                ),
            )
        val failure = assertThrows(Exception::class.java) { queue.updateJob(admitted.copy(status = JobStatus.CANCELLED)) }
        assertTrue(generateSequence<Throwable>(failure) { it.cause }.any { it.message.orEmpty().contains("event fixture rejected") })
        assertEquals(admitted, peer.job(admitted.id))
        assertEquals(cursor, peer.cursor())
    }

    @Test
    fun `a stale worker on an independent context cannot finish after cancellation`() {
        val path = directory.resolve("cancel-race.sqlite")
        val first = BusinessRepositories(PersistenceFixture(path).also { it.installFixtureSource("pt.toonlivre") })
        val second = BusinessRepositories(PersistenceFixture(path))
        val job = first.submit(job())
        assertTrue(first.updateJob(job.copy(status = JobStatus.DOWNLOADING)))
        val downloading = first.job(job.id)!!
        val page = DownloadPage(job.id, "page", 0, reference("page"))
        first.replacePages(job.id, listOf(page))
        assertTrue(
            first.admitPage(
                page.copy(status = PageStatus.ADMITTED, operationId = "lease", leaseOwner = "worker", leaseExpiresAt = 100L),
                downloading.revision,
            ),
        )
        val cancelled = java.util.concurrent.CountDownLatch(1)
        Executors.newFixedThreadPool(2).use { workers ->
            val late =
                workers.submit<Boolean> {
                    check(cancelled.await(5, java.util.concurrent.TimeUnit.SECONDS))
                    second.finishPage(page.copy(status = PageStatus.COMPLETE, fileName = "late.png"), "lease")
                }
            val cancel =
                workers.submit<Boolean> {
                    first.updateJob(downloading.copy(status = JobStatus.CANCELLED)).also { cancelled.countDown() }
                }
            assertTrue(cancel.get(5, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(late.get(5, java.util.concurrent.TimeUnit.SECONDS))
        }
        assertEquals(JobStatus.CANCELLED, second.job(job.id)?.status)
        assertEquals(PageStatus.ADMITTED, second.pages(job.id).single().status)
        assertEquals("job", second.events().last().kind)
    }

    @Test
    fun `page reference refresh keeps verified bytes while failed transactions do not partially update a chapter`() {
        val repository =
            BusinessRepositories(
                PersistenceFixture(directory.resolve("business.sqlite")).also { db ->
                    listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
                },
            )
        val job = repository.submit(job())
        val page =
            DownloadPage(
                job.id,
                "chapter-1:0",
                0,
                reference("chapter-1:0"),
                status = PageStatus.COMPLETE,
                fileName = "original.webp",
                bytes = 9,
                checksum = "original-checksum",
            )
        repository.replacePages(job.id, listOf(page))
        val fresh = reference(page.id).copy(json = """{"metadata":{"readerRef":"renewed-private-reference"}}""")
        repository.replacePages(job.id, listOf(page.copy(reference = fresh, status = PageStatus.PENDING)))
        assertEquals(page.copy(reference = fresh), repository.pages(job.id).single())
        assertThrows(IllegalArgumentException::class.java) { repository.replacePages(job.id, listOf(page, page.copy(id = "another"))) }
        assertEquals(page.copy(reference = fresh), repository.pages(job.id).single())
    }
}
