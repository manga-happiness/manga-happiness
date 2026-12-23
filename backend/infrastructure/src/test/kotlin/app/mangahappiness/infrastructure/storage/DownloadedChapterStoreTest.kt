package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.ChapterOutput
import app.mangahappiness.application.services.DownloadCandidateReconciliationService
import app.mangahappiness.application.services.OutputRemovalService
import app.mangahappiness.application.stores.DownloadCandidateStore
import app.mangahappiness.application.stores.OutputRemovalStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.storage.exposed.adapters.DownloadedChapterRecords
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadedChaptersTable
import org.jetbrains.exposed.v1.jdbc.insert
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class DownloadedChapterStoreTest {
    @TempDir lateinit var directory: Path

    private val fixture by lazy { PersistenceFixture(directory.resolve("business.sqlite")).also { it.installFixtureSource("source") } }
    private val repository by lazy { BusinessRepositories(fixture) }
    private val library by lazy { libraryRepository(fixture) }
    private val removals by lazy { fixture.bean<OutputRemovalStore>() }
    private val candidates by lazy { fixture.bean<DownloadCandidateStore>() }

    private fun reference(id: String) = SourceReference("source", id, """{"id":"$id"}""")

    private val manga = Manga(reference("manga"), "Work")

    private fun chapter(
        id: String,
        number: String?,
    ) = Chapter(reference(id), "manga", "Chapter ${number ?: id}", number)

    private fun relative(id: String) = "library/manga-work-12345678/chapter-c-$id"

    private fun downloaded(
        id: String,
        chapterId: String,
        createdAt: Long = 1,
    ) = DownloadedOutputs.chapter(id, relative(id), chapterId, createdAt = createdAt)

    @Test
    fun `the database keeps one downloaded chapter per key of a work and per identity without a key`() {
        val entry = library.add(CatalogSnapshot(MangaDetails(manga, listOf(chapter("c1", "1")), "fixture-a"), 1))
        val key = checkNotNull(entry.chapter("c1")?.key)
        repository.register(downloaded("keyed", "c1"))
        val keyed = checkNotNull(repository.downloaded("keyed"))
        assertEquals(entry.libraryId to key, keyed.libraryId to keyed.chapterKey)
        repository.register(downloaded("outside", "x1").copy(sourceId = "other", mangaId = "other"))
        // Inserting past the store (as a buggy writer would) is refused by the unique indexes.
        fixture.write {}
        for (duplicate in listOf(
            keyed.copy(id = "same-key", relativePath = relative("same-key")),
            checkNotNull(repository.downloaded("outside")).copy(id = "same-identity", relativePath = relative("same-identity")),
            keyed.copy(id = "same-path", chapterId = "elsewhere", chapterKey = null, libraryId = null),
        )) {
            assertThrows<Exception> { fixture.write { DownloadedChaptersTable.insert { DownloadedChapterRecords.write(it, duplicate) } } }
        }
        // A downloaded chapter linked to its work but without a key is unique by identity too.
        repository.register(downloaded("unlisted", "never-listed"))
        val unlisted = checkNotNull(repository.downloaded("unlisted"))
        assertEquals(entry.libraryId, unlisted.libraryId)
        assertNull(unlisted.chapterKey)
        assertThrows<Exception> {
            fixture.write {
                DownloadedChaptersTable.insert {
                    DownloadedChapterRecords.write(
                        it,
                        unlisted.copy(id = "unlisted-2", relativePath = relative("unlisted-2"), libraryId = null),
                    )
                }
            }
        }
    }

    @Test
    fun `registering replaces the downloaded chapter of the same chapter and records its output for removal`() {
        repository.register(downloaded("first", "c1", 1))
        val registration = repository.register(downloaded("second", "c1", 2))
        assertEquals("first", registration.replaced.single().id)
        assertEquals(listOf("second"), repository.all().map { it.id })
        assertEquals(listOf(relative("first") to "first"), removals.removals().map { it.relativePath to it.downloadId })
        // Registering the same id again updates it in place.
        repository.register(downloaded("second", "c1", 3))
        assertEquals(3L, repository.downloaded("second")?.createdAt)
        assertEquals(1, removals.removals().size)
        // Deleting checks the recorded path; discarding records the output for removal.
        assertFalse(repository.delete("second", "library/other"))
        assertTrue(repository.discard("second", "TEST"))
        assertTrue(repository.all().isEmpty())
        assertEquals(setOf("first", "second"), removals.removals().mapTo(mutableSetOf()) { it.downloadId })
    }

    @Test
    fun `a chapter listed after its download takes its key and two downloads the list joins are reconciled`() {
        val entry = library.add(CatalogSnapshot(MangaDetails(manga, listOf(chapter("c1", "1")), "fixture-a"), 1))
        // Downloaded before the list had it: linked to the work, without a key.
        repository.register(downloaded("late", "c2", 5))
        assertNull(repository.downloaded("late")?.chapterKey)
        // A repost of c1 downloaded by its new id before the list knew it, next to the download of c1.
        repository.register(downloaded("old", "c1", 1))
        repository.register(downloaded("repost", "c1-new", 9).copy(chapterNumber = null))
        assertNull(repository.downloaded("repost")?.chapterKey)

        // The check lists c2 and turns c1 into c1-new (same number): both get keys in the same transaction.
        val stored = checkNotNull(library.entryById(entry.libraryId))
        val changed = CatalogSnapshot(MangaDetails(manga, listOf(chapter("c2", "2"), chapter("c1-new", "1")), "fixture-a"), 2)
        assertTrue(library.refreshSnapshot(stored.identity, stored.membershipRevision, changed, DiscoveryOrigin.MANUAL, null).published)
        val listed = checkNotNull(library.entryById(entry.libraryId))
        assertEquals(listed.chapter("c2")?.key, repository.downloaded("late")?.chapterKey)
        // Both downloads are now of one number: the most recent is read, the other waits for the reconciliation.
        assertEquals(listed.chapter("c1")?.key, listed.chapter("c1-new")?.key)
        assertNull(repository.downloaded("old"))
        assertTrue(candidates.hasCandidates())
        assertEquals("1", repository.downloaded("repost")?.chapterNumber)

        val outputs = DownloadedOutputs(directory.resolve("downloads"))
        outputs.write("old", relative = relative("old"))
        outputs.write("repost", relative = relative("repost"))
        DownloadCandidateReconciliationService(candidates, LocalChapterOutputReader(outputs.root)).run()
        val kept = checkNotNull(repository.downloaded("repost"))
        assertEquals(listed.chapter("c1-new")?.key, kept.chapterKey)
        assertNull(repository.downloaded("old"))
        assertEquals(listOf("old"), removals.removals().map { it.downloadId })
        assertFalse(candidates.hasCandidates())
    }

    @Test
    fun `a number has one download, whichever variant it is of`() {
        library.add(
            CatalogSnapshot(MangaDetails(manga, listOf(chapter("c5v2", "5"), chapter("c5", "5"), chapter("c4", "4")), "fixture-a"), 1),
        )
        repository.register(downloaded("other", "c4", 1))
        repository.register(downloaded("first", "c5", 1))
        assertEquals(listOf("first"), repository.register(downloaded("second", "c5v2", 2)).replaced.map { it.id })
        assertEquals(listOf("second"), repository.register(downloaded("third", "c5", 3)).replaced.map { it.id })
        assertEquals(setOf("other", "third"), repository.all().mapTo(mutableSetOf()) { it.id })
        assertEquals(setOf("first", "second"), removals.removals().mapTo(mutableSetOf()) { it.downloadId })
        // Past the store, the database refuses a second one.
        val third = checkNotNull(repository.downloaded("third"))
        assertThrows<Exception> {
            fixture.write {
                DownloadedChaptersTable.insert {
                    DownloadedChapterRecords.write(it, third.copy(id = "fourth", relativePath = relative("fourth"), chapterKey = null))
                }
            }
        }
        // Outside the library the number belongs to the source work.
        val outside = downloaded("o1", "x", 1).copy(mangaId = "outside", chapterNumber = "7")
        repository.register(outside)
        val replaced = repository.register(outside.copy(id = "o2", chapterId = "y", relativePath = relative("o2"))).replaced
        assertEquals(listOf("o1"), replaced.map { it.id })
    }

    @Test
    fun `chapters without a number never replace each other`() {
        library.add(CatalogSnapshot(MangaDetails(manga, listOf(chapter("extra", null), chapter("prologue", null)), "fixture-a"), 1))
        repository.register(downloaded("a", "extra").copy(chapterNumber = null))
        repository.register(downloaded("b", "prologue").copy(chapterNumber = null))
        assertEquals(setOf("a", "b"), repository.all().mapTo(mutableSetOf()) { it.id })
    }

    @Test
    fun `a list that exchanges two numbers moves both downloads, and one that joins them keeps the newest`() {
        val entry = library.add(CatalogSnapshot(MangaDetails(manga, listOf(chapter("b", "2"), chapter("a", "1")), "fixture-a"), 1))
        repository.register(downloaded("of-a", "a", 1))
        repository.register(downloaded("of-b", "b", 2))

        fun refresh(vararg chapters: Chapter) {
            val stored = checkNotNull(library.entryById(entry.libraryId))
            val snapshot = CatalogSnapshot(MangaDetails(manga, chapters.toList(), "fixture-a"), stored.snapshot.obtainedAt + 1)
            assertTrue(
                library.refreshSnapshot(stored.identity, stored.membershipRevision, snapshot, DiscoveryOrigin.MANUAL, null).published,
            )
        }
        refresh(chapter("b", "1"), chapter("a", "2"))
        assertEquals("2" to "1", repository.downloaded("of-a")?.chapterNumber to repository.downloaded("of-b")?.chapterNumber)
        refresh(chapter("b", "2"), chapter("a", "2"))
        assertEquals(listOf("of-b"), repository.all().map { it.id })
        assertEquals(
            listOf("of-a"),
            candidates
                .groups()
                .single()
                .candidates
                .map { it.chapter.id }
                .minus("of-b"),
        )
    }

    @Test
    fun `admitting a work links its downloaded chapters with the keys of its list`() {
        repository.register(downloaded("before", "c1"))
        repository.register(downloaded("unlisted", "c9"))
        val other = downloaded("other", "x1").copy(sourceId = "source", mangaId = "other")
        repository.register(other)
        assertNull(repository.downloaded("before")?.libraryId)

        val entry = library.add(CatalogSnapshot(MangaDetails(manga, listOf(chapter("c1", "1")), "fixture-a"), 1))
        val before = checkNotNull(repository.downloaded("before"))
        assertEquals(entry.libraryId to entry.chapter("c1")?.key, before.libraryId to before.chapterKey)
        val unlisted = checkNotNull(repository.downloaded("unlisted"))
        assertEquals(entry.libraryId to null, unlisted.libraryId to unlisted.chapterKey)
        assertNull(repository.downloaded("other")?.libraryId)
    }

    @Test
    fun `a completion registers the downloaded chapter with the job and replaces the previous one`() {
        fun processing(id: String): DownloadJob {
            val job =
                repository.submit(
                    DownloadJob(
                        id,
                        "source",
                        "manga",
                        "c1",
                        "Work",
                        "Chapter 1",
                        reference("c1"),
                        OutputOptions(true, false, 100),
                        createdAt = 1,
                        updatedAt = 1,
                        sourceRevision = "fixture-a",
                        chapterNumber = "1",
                    ),
                )
            assertTrue(repository.updateJob(job.copy(status = JobStatus.PROCESSING)))
            return checkNotNull(repository.job(id))
        }

        val first = processing("first")
        val output = ChapterOutput("${relative("first")}.cbz", 2, 3, null, 42)
        // Only a processing job at its revision completes.
        assertFalse(repository.complete(first.copy(status = JobStatus.COMPLETED, revision = 0), output))
        assertNull(repository.downloaded("first"))
        assertTrue(repository.complete(first.copy(status = JobStatus.COMPLETED, updatedAt = 50), output))
        val registered = checkNotNull(repository.downloaded("first"))
        assertEquals(
            listOf("${relative("first")}.cbz", "3", "42", "50", "DOWNLOADED", "1"),
            registered.let {
                listOf(it.relativePath, "${it.fileCount}", "${it.bytes}", "${it.createdAt}", it.origin.name, "${it.chapterNumber}")
            },
        )
        assertEquals(JobStatus.COMPLETED, repository.job("first")?.status)

        // A completion with a warning of the same chapter replaces it; the old output goes to removal.
        val second = processing("second")
        assertTrue(
            repository.complete(
                second.copy(status = JobStatus.COMPLETED_WITH_WARNING, warning = "split", updatedAt = 60),
                ChapterOutput("${relative("second")}.cbz", 2, 2, "split", 10),
            ),
        )
        assertEquals(listOf("second"), repository.all().map { it.id })
        assertEquals(listOf("first"), removals.removals().map { it.downloadId })
        assertEquals(DownloadOrigin.DOWNLOADED, repository.downloaded("second")?.origin)
    }

    @Test
    fun `relocating moves a downloaded chapter to the other container only from the path and format it records`() {
        val entry = library.add(CatalogSnapshot(MangaDetails(manga, listOf(chapter("c1", "1")), "fixture-a"), 1))
        repository.register(downloaded("folder", "c1"))
        val before = checkNotNull(repository.downloaded("folder"))
        val cbz = "${relative("folder")}.cbz"

        // Success: path, format and size change; the id, key, identity, origin, date and file count stay.
        assertTrue(repository.relocated("folder", relative("folder"), cbz, OutputFormat.CBZ, 99))
        val moved = checkNotNull(repository.downloaded("folder"))
        assertEquals(before.copy(relativePath = cbz, format = OutputFormat.CBZ, bytes = 99), moved)
        assertEquals(entry.chapter("c1")?.key, moved.chapterKey)
        // The path (and format) it records is already another one: nothing changes.
        assertFalse(repository.relocated("folder", relative("folder"), cbz, OutputFormat.CBZ, 1))
        // The format must be the other one, even at the recorded path.
        assertFalse(repository.relocated("folder", cbz, relative("folder"), OutputFormat.CBZ, 1))
        assertEquals(moved, repository.downloaded("folder"))
        // And back to the folder.
        assertTrue(repository.relocated("folder", cbz, relative("folder"), OutputFormat.FOLDER, 7))
        assertEquals(before.copy(bytes = 7), repository.downloaded("folder"))

        // A path another downloaded chapter records is refused without an exception and changes nothing.
        repository.register(downloaded("other", "c2"))
        assertFalse(repository.relocated("folder", relative("folder"), relative("other"), OutputFormat.CBZ, 1))
        assertEquals(before.copy(bytes = 7), repository.downloaded("folder"))
        assertEquals(relative("other"), repository.downloaded("other")?.relativePath)

        // A deleted downloaded chapter is not brought back.
        assertTrue(repository.delete("folder", relative("folder")))
        assertFalse(repository.relocated("folder", relative("folder"), cbz, OutputFormat.CBZ, 1))
        assertNull(repository.downloaded("folder"))
        assertTrue(removals.removals().isEmpty())
    }

    @Test
    fun `the removal processor deletes recorded outputs it owns, skips the rest and retries failures`() {
        val outputs = DownloadedOutputs(directory.resolve("downloads"))
        val store = LocalChapterOutputStore(outputs.root)
        val service = OutputRemovalService(removals, repository, store, MemoryDownloadedChapterGuard())
        val deleted = outputs.write("deleted")
        val foreign = outputs.write("foreign", manifestId = "someone-else", withDownloadId = false)
        val current = outputs.write("current")
        repository.register(downloaded("deleted", "c1"))
        repository.register(downloaded("foreign", "c2"))
        repository.register(downloaded("current", "c3"))
        repository.discard("deleted", "TEST")
        repository.discard("foreign", "TEST")
        repository.discard("current", "TEST")
        // The missing output, and an id that has a downloaded chapter again (a restore brought it back).
        repository.register(downloaded("missing", "c4"))
        repository.discard("missing", "TEST")
        repository.register(downloaded("current", "c3"))

        assertEquals(4, service.run())
        assertFalse(outputs.exists(deleted))
        assertTrue(outputs.exists(foreign), "an output whose manifest names another id is kept")
        assertTrue(outputs.exists(current), "an id with a downloaded chapter keeps its output")
        assertTrue(removals.removals().isEmpty())

        // A failure on the disk keeps the removal for the next run.
        val locked = outputs.write("locked")
        repository.register(downloaded("locked", "c5"))
        repository.discard("locked", "TEST")
        val failing =
            OutputRemovalService(
                removals,
                repository,
                object : app.mangahappiness.application.stores.ChapterOutputStore {
                    override fun usageBytes() = 0L

                    override fun removeOutput(
                        relativePath: String,
                        downloadId: String,
                    ): Long = throw java.io.UncheckedIOException(java.io.IOException("busy"))
                },
                MemoryDownloadedChapterGuard(),
            )
        assertEquals(0, failing.run())
        assertEquals(listOf("locked"), removals.removals().map { it.downloadId })
        assertEquals(1, service.run())
        assertFalse(outputs.exists(locked))
    }
}
