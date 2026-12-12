package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.QueueFailure
import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.library.LibraryAdmission
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.DownloadBusinessService
import app.mangahappiness.infrastructure.storage.exposed.tables.ChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.MangasTable
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.Executors

@WithPersistence
class DownloadServiceTest {
    @TempDir lateinit var directory: Path

    private fun reference(id: String) = SourceReference("source", id, """{"id":"$id","metadata":{"id":"9007199254740993"}}""")

    private val manga get() = Manga(reference("manga"), "Title")
    private val chapter get() = Chapter(reference("chapter"), "manga", "Chapter")

    @Test
    fun `concurrent submissions return committed original with stable output options across restart`() {
        val path = directory.resolve("queue.sqlite")
        val repository =
            BusinessRepositories(
                PersistenceFixture(path).also { db ->
                    listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
                },
            )
        val service = DownloadService(repository, repository, repository)
        repository.saveSettings(DownloadSettings(saveAsCbz = false, splitTallImages = false))
        val ids =
            Executors.newFixedThreadPool(4).use { executor ->
                (1..12)
                    .map {
                        executor.submit<String> {
                            service
                                .submit(
                                    manga,
                                    listOf(chapter, chapter),
                                    sourceRevision = "fixture-a",
                                ).single()
                                .id
                        }
                    }.map { it.get() }
            }
        assertEquals(1, ids.distinct().size)
        val restored =
            BusinessRepositories(
                PersistenceFixture(path).also { db ->
                    listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
                },
            )
        restored.saveSettings(DownloadSettings())
        val job = restored.jobs().single()
        assertEquals(JobStatus.QUEUED, job.status)
        assertEquals(false, job.options.saveAsCbz)
        assertEquals(false, job.options.splitTallImages)
        assertEquals(chapter.reference, job.chapterReference)
        assertEquals(manga, job.mangaSnapshot)
        assertEquals(job, service.submit(manga, listOf(chapter), sourceRevision = "fixture-a").single())
        assertTrue(restored.events().any { it.jobId == job.id })
        assertThrows(IllegalArgumentException::class.java) {
            service.submit(manga, listOf(chapter.copy(mangaId = "other")), sourceRevision = "fixture-a")
        }
        assertEquals(1, restored.jobs().size)
    }

    @Test
    fun `a job of a library work records the chapter key, a catalog job none, and the key never changes`() {
        val path = directory.resolve("keys.sqlite")
        val repository = BusinessRepositories(PersistenceFixture(path).also { it.installFixtureSource("source") })
        val service = DownloadService(repository, repository, repository)
        val entry = repository.add(CatalogSnapshot(MangaDetails(manga, listOf(chapter), "fixture-a"), 1))
        val key = entry.chapters.single().key
        assertNotNull(key)
        val library =
            service
                .submit(manga, listOf(chapter), "fixture-a", LibraryAdmission(entry.libraryId, entry.bindingRevision))
                .single()
        assertEquals(key, library.chapterKey)
        assertEquals(entry.libraryId, library.libraryId)

        val outside = Manga(reference("outside"), "Outside")
        val catalog = service.submit(outside, listOf(Chapter(reference("other-chapter"), "outside", "Chapter")), "fixture-a").single()
        assertNull(catalog.chapterKey)

        val paused = service.pause(library.id)
        assertEquals(key, paused.chapterKey)
        val reopened = BusinessRepositories(PersistenceFixture(path).also { it.installFixtureSource("source") })
        assertEquals(key, reopened.job(library.id)?.chapterKey)
        assertNull(reopened.job(catalog.id)?.chapterKey)
    }

    @Test
    fun `job survives removal of all catalog records and restart with progress and snapshot intact`() {
        val path = directory.resolve("independent.sqlite")
        val database =
            PersistenceFixture(path).also { db ->
                listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
            }
        val repository = BusinessRepositories(database)
        val service = DownloadService(repository, repository, repository)
        val admitted = service.submit(manga, listOf(chapter), sourceRevision = "fixture-a").single()
        val paused = service.pause(admitted.id)
        database.write {
            ChaptersTable.deleteAll()
            MangasTable.deleteAll()
        }
        val restored =
            BusinessRepositories(
                PersistenceFixture(path).also { db ->
                    listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
                },
            )
        assertEquals(paused, restored.job(admitted.id))
        val resumed = DownloadService(restored, restored, restored).resume(admitted.id)
        assertEquals(manga, resumed.mangaSnapshot)
        assertEquals(chapter.reference, resumed.chapterReference)
        assertEquals(admitted.options, resumed.options)
        assertEquals(JobStatus.QUEUED, resumed.status)
        assertEquals(null, restored.manga("source", "manga"))
    }

    @Test
    fun `state machine rejects stale workers terminal resume and premature completion`() {
        val repository =
            BusinessRepositories(
                PersistenceFixture(directory.resolve("queue.sqlite")).also { db ->
                    listOf("source", "pt.toonlivre", "a", "b", "c").forEach { db.installFixtureSource(it) }
                },
            )
        val service = DownloadService(repository, repository, repository)
        val original = service.submit(manga, listOf(chapter), sourceRevision = "fixture-a").single()
        assertThrows(IllegalArgumentException::class.java) { DownloadBusinessService.transition(original, JobStatus.COMPLETED, 2) }
        assertEquals(JobStatus.PAUSED, service.pause(original.id).status)
        assertEquals(false, repository.updateJob(DownloadBusinessService.transition(original, JobStatus.FETCHING_PAGES, 3)))
        assertEquals(JobStatus.QUEUED, service.resume(original.id).status)
        assertEquals(JobStatus.CANCELLED, service.cancel(original.id).status)
        assertThrows(QueueFailure::class.java) { service.resume(original.id) }
        assertThrows(QueueFailure::class.java) { service.retry(original.id) }
        val next = service.submit(manga, listOf(chapter), sourceRevision = "fixture-a").single()
        assertTrue(next.id != original.id)
        var running = DownloadBusinessService.transition(next, JobStatus.FETCHING_PAGES, 4)
        assertTrue(repository.updateJob(running))
        running = repository.job(next.id)!!
        assertTrue(repository.updateJob(DownloadBusinessService.transition(running, JobStatus.FAILED, 5)))
        assertEquals(JobStatus.QUEUED, service.retry(next.id).status)
    }
}
