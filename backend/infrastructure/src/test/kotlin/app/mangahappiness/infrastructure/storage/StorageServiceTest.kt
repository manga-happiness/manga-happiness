package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.StorageFailure
import app.mangahappiness.application.models.StorageCleanup
import app.mangahappiness.application.services.StorageService
import app.mangahappiness.application.stores.ChapterOutputStore
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.source.SourceReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@WithPersistence
class StorageServiceTest {
    @TempDir lateinit var directory: Path

    private lateinit var fixture: PersistenceFixture
    private lateinit var repository: BusinessRepositories
    private lateinit var outputs: LocalChapterOutputStore
    private val manga by lazy { Files.createDirectories(directory.resolve("downloads/library/manga-Title-0123abcd")).toRealPath() }

    private fun service(chapters: ChapterOutputStore? = null): StorageService {
        fixture =
            PersistenceFixture(directory.resolve("business.sqlite")).also { it.installFixtureSource() }
        repository = BusinessRepositories(fixture)
        outputs = LocalChapterOutputStore(directory.resolve("downloads"))
        return StorageService(fixture.bean<LibraryCoverStore>(), chapters ?: outputs, repository, MemoryDownloadedChapterGuard())
    }

    /** A job in [status]; a completed one has a downloaded chapter with an output of the processor's layout. */
    private fun job(
        id: String,
        status: JobStatus,
    ): DownloadJob {
        val submitted =
            repository.submit(
                DownloadJob(
                    id,
                    "source",
                    "manga",
                    id,
                    "Title",
                    "Chapter",
                    SourceReference("source", id, """{"id":"$id"}"""),
                    OutputOptions(false, false, 100),
                    createdAt = 1,
                    updatedAt = 1,
                    sourceRevision = "fixture-a",
                ),
            )
        if (status == JobStatus.QUEUED) return submitted
        val folder = output(id)
        assertTrue(repository.updateJob(submitted.copy(status = status, outputFileCount = 1)))
        val job = checkNotNull(repository.job(id))
        if (status == JobStatus.COMPLETED || status == JobStatus.COMPLETED_WITH_WARNING) {
            repository.downloadedBy(
                job,
                directory
                    .resolve("downloads")
                    .toRealPath()
                    .relativize(folder)
                    .joinToString("/"),
            )
        }
        return job
    }

    private fun output(id: String): Path {
        val folder = Files.createDirectories(manga.resolve("chapter-Chapter-$id"))
        Files.write(folder.resolve("000000__000000.png"), ByteArray(10))
        Files.writeString(folder.resolve("manifest.json"), """{"downloadId":"$id"}""")
        return folder
    }

    private fun folder(id: String): Path = manga.resolve("chapter-Chapter-$id")

    private fun size(folder: Path): Long = Files.list(folder).use { stream -> stream.mapToLong(Files::size).sum() }

    @Test
    fun `usage and chapter deletion delete downloaded chapters and keep every job in the history`() {
        val service = service()
        val done = job("done", JobStatus.COMPLETED)
        val warned = job("warned", JobStatus.COMPLETED_WITH_WARNING)
        val queued = job("queued", JobStatus.QUEUED)
        assertTrue(repository.updateJob(job("paused", JobStatus.QUEUED).copy(status = JobStatus.PAUSED)))
        val paused = checkNotNull(repository.job("paused"))
        // A failed job's leftover folder has no downloaded chapter: it is never deleted here.
        val failed = job("failed", JobStatus.FAILED)
        val processing = Files.createDirectories(directory.resolve("downloads/staging/.processing/queued")).resolve("page")
        Files.write(processing, ByteArray(99))
        val expected = size(folder("done")) + size(folder("warned"))
        val failedBytes = size(folder("failed"))
        assertEquals(expected + failedBytes, service.usage().chaptersBytes)
        assertEquals(0, service.usage().coversBytes)

        assertEquals(StorageCleanup(expected, 2, 0), service.deleteChapters())
        assertTrue(repository.all().isEmpty())
        assertEquals(done, repository.job("done"))
        assertEquals(warned, repository.job("warned"))
        assertEquals(queued, repository.job("queued"))
        assertEquals(paused, repository.job("paused"))
        assertEquals(failed, repository.job("failed"))
        assertTrue(Files.exists(folder("failed")))
        assertTrue(Files.exists(processing))
        assertEquals(failedBytes, service.usage().chaptersBytes)
        assertEquals(StorageCleanup(0, 0, 0), service.deleteChapters())
    }

    @Test
    fun `a partial failure keeps the downloaded chapters it could not delete and a repeated deletion removes what is left`() {
        val service = service()
        job("good", JobStatus.COMPLETED)
        job("conflicted", JobStatus.COMPLETED)
        val manifest = folder("conflicted").resolve("manifest.json")
        Files.writeString(manifest, """{"downloadId":"someone-else"}""")
        val failure = assertThrows(StorageFailure::class.java) { service.deleteChapters() }
        assertEquals("STORAGE_PARTIAL_CLEANUP", failure.code)
        assertEquals(1, failure.cleanup?.removed)
        assertEquals(1, failure.cleanup?.failed)
        assertNull(repository.downloaded("good"))
        assertNotNull(repository.downloaded("conflicted"))
        assertTrue(Files.exists(manifest))

        Files.writeString(manifest, """{"downloadId":"conflicted"}""")
        assertEquals(1, service.deleteChapters().removed)
        assertNull(repository.downloaded("conflicted"))
        assertFalse(Files.exists(manifest))
    }

    @Test
    fun `a single deletion removes only that downloaded chapter and keeps the job`() {
        val service = service()
        val done = job("done", JobStatus.COMPLETED)
        job("other", JobStatus.COMPLETED)
        val queued = job("queued", JobStatus.QUEUED)
        val bytes = size(folder("done"))

        assertEquals(StorageCleanup(bytes, 1, 0), service.deleteChapter("done"))
        assertNull(repository.downloaded("done"))
        assertEquals(done, repository.job("done"))
        assertFalse(Files.exists(folder("done")))
        assertNotNull(repository.downloaded("other"))
        assertTrue(Files.exists(folder("other")))

        for (id in listOf("done", "queued", "missing")) {
            assertEquals("CHAPTER_OUTPUT_NOT_FOUND", assertThrows(StorageFailure::class.java) { service.deleteChapter(id) }.code)
        }
        assertEquals(queued, repository.job("queued"))
    }

    @Test
    fun `an output deleted before an interruption loses its record on the next run`() {
        val service = service()
        val done = checkNotNull(repository.let { job("done", JobStatus.COMPLETED) }.let { repository.downloaded(it.id) })
        assertTrue(outputs.removeOutput(done.relativePath, done.id) > 0)
        assertEquals(StorageCleanup(0, 1, 0), service.deleteChapters())
        assertNull(repository.downloaded("done"))
    }

    @Test
    fun `covers are removed without changing library entries`() {
        val service = service()
        val entry =
            libraryRepository(fixture).add(
                CatalogSnapshot(
                    MangaDetails(Manga(SourceReference("source", "m", """{"id":"m"}"""), "Title"), emptyList(), "fixture-a"),
                    1,
                ),
            )
        val store = fixture.bean<LibraryCoverStore>()
        store.save(entry.libraryId, entry.bindingRevision, "image/png", ByteArray(7), null)
        assertEquals(7, service.usage().coversBytes)
        assertEquals(StorageCleanup(7, 0, 0), service.deleteCovers())
        assertEquals(0, service.usage().coversBytes)
        assertEquals(entry, libraryRepository(fixture).entryById(entry.libraryId))
    }

    @Test
    fun `a deletion in progress rejects another one and measuring failures are typed`() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blocking =
            object : ChapterOutputStore {
                override fun usageBytes(): Long = throw FileFailure("LINKED_STORAGE_PATH")

                override fun removeOutput(
                    relativePath: String,
                    downloadId: String,
                ): Long {
                    started.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                    return 0
                }
            }
        val service = service(blocking)
        job("done", JobStatus.COMPLETED)
        assertEquals("STORAGE_UNAVAILABLE", assertThrows(StorageFailure::class.java) { service.usage() }.code)
        Executors.newSingleThreadExecutor().use { executor ->
            val running = executor.submit<StorageCleanup> { service.deleteChapters() }
            assertTrue(started.await(10, TimeUnit.SECONDS))
            for (action in listOf(service::deleteChapters, service::deleteCovers)) {
                assertEquals("STORAGE_OPERATION_IN_PROGRESS", assertThrows(StorageFailure::class.java) { action() }.code)
            }
            release.countDown()
            assertEquals(1, running.get(10, TimeUnit.SECONDS).removed)
        }
        assertEquals(StorageCleanup(0, 0, 0), service.deleteCovers())
    }
}
