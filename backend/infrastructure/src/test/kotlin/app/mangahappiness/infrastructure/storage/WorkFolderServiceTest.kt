package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.ChapterMove
import app.mangahappiness.application.models.ServedImageEncoding
import app.mangahappiness.application.models.StagedImportItem
import app.mangahappiness.application.ports.ChapterOutputRewrite
import app.mangahappiness.application.ports.WorkFolderFiles
import app.mangahappiness.application.services.ChapterAdoptionService
import app.mangahappiness.application.services.ReadableChapters
import app.mangahappiness.application.services.WorkFolderService
import app.mangahappiness.application.stores.OutputRemovalStore
import app.mangahappiness.application.stores.ServerWorkRemovalStore
import app.mangahappiness.application.stores.WorkFolderStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.WorkFolder
import app.mangahappiness.domain.models.download.WorkFolderOwner
import app.mangahappiness.domain.models.imports.ImportItemKind
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.library.WorkMetadataEdit
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.storage.exposed.adapters.WorkFolderRecords
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile
import kotlin.concurrent.thread

/** The one folder of each work: placement, a name that never changes, and the one unification of older folders. */
@WithPersistence
internal class WorkFolderServiceTest {
    @TempDir
    lateinit var directory: Path

    private lateinit var fixture: ChapterImportFixture
    private lateinit var outputs: DownloadedOutputs
    private val lines = mutableListOf<String>()
    private val log =
        object : WorkLog {
            override fun <T> within(
                context: Map<String, String>,
                block: () -> T,
            ): T = block()

            override fun warn(message: String) {
                lines += "WARN $message"
            }

            override fun info(message: String) {
                lines += "INFO $message"
            }
        }

    @BeforeEach
    fun open() {
        fixture = ChapterImportFixture(directory)
        fixture.database.installFixtureSource("other")
        outputs = DownloadedOutputs(fixture.downloads)
    }

    private val store: WorkFolderStore get() = fixture.database.bean()
    private val library: Path get() = fixture.downloads.resolve("library")

    private fun service(
        files: WorkFolderFiles = LocalWorkFolderFiles(fixture.downloads),
        retryMillis: Long = 60_000,
    ) = WorkFolderService(
        store,
        fixture.repository,
        files,
        fixture.guard,
        ChapterOutputRewriter(fixture.downloads, fixture.guard, fixture.repository::downloaded),
        log = log,
        retryMillis = retryMillis,
    )

    private fun folders(): Set<String> =
        if (Files.isDirectory(library)) {
            Files.list(library).use { list ->
                list.map { it.fileName.toString() }.toList().toSet()
            }
        } else {
            emptySet()
        }

    private fun chapters(vararg numbers: Int) = numbers.map { fixture.chapter("c$it", "$it") }

    /** Registers an output written in the folder [work], as an earlier version of the layout did. */
    private fun legacy(
        id: String,
        entry: LibraryEntry?,
        work: String,
        chapterId: String = "c-$id",
        createdAt: Long = 1,
        title: String = "Work",
        cbz: Boolean = false,
        mangaId: String = "manga",
    ): DownloadedChapter {
        val identity = mapOf("sourceId" to "source", "mangaId" to mangaId, "chapterId" to chapterId)
        val path = outputs.write(id, cbz = cbz, chapter = identity, work = work)
        return fixture.repository
            .register(
                DownloadedOutputs
                    .chapter(id, path, chapterId, libraryId = entry?.libraryId, createdAt = createdAt, mangaId = mangaId)
                    .copy(mangaTitle = title),
            ).chapter
    }

    private fun migrate(
        entry: LibraryEntry,
        title: String,
        keptTitle: String? = null,
        numbers: List<Int> = listOf(1, 2, 3),
    ): LibraryEntry {
        val manga = Manga(SourceReference("other", "m2", """{"id":"m2"}"""), title)
        val listed = numbers.reversed().map { Chapter(SourceReference("other", "o$it", """{"id":"o$it"}"""), "m2", "Chapter $it", "$it") }
        return fixture.repository.migrate(
            entry.libraryId,
            entry.bindingRevision,
            CatalogSnapshot(MangaDetails(manga, listed, "fixture-a"), 20),
            "fixture-a",
            keptTitle,
        )
    }

    private fun recorded(id: String) = checkNotNull(fixture.repository.downloaded(id))

    private fun readable(id: String) = fixture.reader.images(recorded(id)) != null

    @Test
    fun `a work keeps one folder whatever its source and name become`() {
        val entry = fixture.work("Solo", "manga", chapters(3, 2, 1))
        val folders = service()
        val work = MangaIdentity("source", "manga")
        val first = folders.place(entry.libraryId, work, "ignored")
        assertEquals("Solo [${entry.libraryId}]", first.name)
        migrate(entry, "Another name", keptTitle = "Solo")
        // The same folder serves the new source, named by the work and not by the download.
        assertEquals(first, folders.place(entry.libraryId, MangaIdentity("other", "m2"), "Whatever"))
        assertEquals(1, store.folders().size)
    }

    @Test
    fun `works with one name never share a folder`() {
        val a = fixture.work("Same", "a", emptyList())
        val b = fixture.work("Same", "b", emptyList())
        val folders = service()
        val names = listOf(a, b).map { entry -> folders.place(entry.libraryId, checkNotNull(entry.binding), "x").name }
        assertEquals(2, names.toSet().size)
    }

    @Test
    fun `folders split by earlier migrations become one without touching the pages`() {
        val entry = fixture.work("Solo", "manga", chapters(3, 2, 1))
        val before =
            listOf("manga-Old name-11111111", "manga-Solo-22222222", "manga-Solo-33333333").mapIndexed { index, work ->
                legacy("job-$index", entry, work, chapterId = "c${index + 1}", title = "Solo", cbz = index == 1)
            }
        val images = before.map { checkNotNull(fixture.reader.images(it)) }
        val folders = service()
        folders.unite()

        val folder = "Solo [${entry.libraryId}]"
        assertEquals(setOf(folder), folders())
        for ((index, chapter) in before.withIndex()) {
            val now = recorded(chapter.id)
            assertEquals(chapter.copy(relativePath = "library/$folder/${chapter.relativePath.substringAfterLast('/')}"), now)
            assertEquals(images[index], fixture.reader.images(now))
        }
        // It happened once: nothing waits any more, and another start does not even look at the disk.
        assertTrue(store.waiting().isEmpty())
        lines.clear()
        val untouched =
            object : WorkFolderFiles by LocalWorkFolderFiles(fixture.downloads) {
                override fun present(): Boolean = error("The disk was read again")
            }
        assertFalse(service(untouched).unite())
        assertTrue(lines.isEmpty(), lines.toString())
    }

    @Test
    fun `files the server did not register stay in the old folder`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        Files.writeString(library.resolve("manga-Solo-22222222/cover.jpg"), "mine")
        service().unite()
        assertTrue(readable("job-1"))
        assertEquals("mine", Files.readString(library.resolve("manga-Solo-22222222/cover.jpg")))
        assertEquals(setOf("Solo [${entry.libraryId}]", "manga-Solo-22222222"), folders())
    }

    @Test
    fun `a move interrupted before its record is finished by the next look at the chapter`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        val chapter = legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        val folders = service()
        val folder = folders.place(entry.libraryId, MangaIdentity("source", "manga"), "x").name
        val target = library.resolve(folder).resolve(chapter.relativePath.substringAfterLast('/'))
        Files.createDirectories(target.parent)
        Files.move(fixture.downloads.resolve(chapter.relativePath), target)

        assertNull(fixture.reader.images(chapter))
        val reader = CurrentChapterOutputReader(fixture.reader, folders::settle)
        assertNotNull(reader.images(chapter))
        assertEquals("library/$folder/${target.fileName}", recorded("job-1").relativePath)
    }

    @Test
    fun `an occupied place keeps the chapter where it is and the others go on`() {
        val entry = fixture.work("Solo", "manga", chapters(2, 1))
        val blocked = legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        legacy("job-2", entry, "manga-Solo-22222222", chapterId = "c2", title = "Solo")
        val folder = "Solo [${entry.libraryId}]"
        val target = library.resolve(folder).resolve(blocked.relativePath.substringAfterLast('/'))
        Files.createDirectories(target)
        Files.writeString(target.resolve("other.txt"), "not ours")
        service().unite()
        assertEquals(blocked, recorded("job-1"))
        assertTrue(readable("job-1"))
        assertEquals("library/$folder/chapter-c-job-2", recorded("job-2").relativePath)
        assertEquals("not ours", Files.readString(target.resolve("other.txt")))
        assertEquals(1, lines.count { "OCCUPIED" in it })
        // It is not tried over and over: it waits for the next start.
        assertFalse(service().unite())
        assertEquals(listOf("job-1"), store.waiting().map { it.id })
    }

    @Test
    fun `the folder never changes its name, whoever renames the work`() {
        val entry = fixture.work("Solo", "manga", chapters(2, 1))
        val folders = service()
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo", cbz = true)
        folders.unite()
        val folder = folders.place(entry.libraryId, checkNotNull(entry.binding), "x")
        assertEquals("Solo [${entry.libraryId}]", folder.name)
        val details = entry.snapshot.details
        val renamedThere = CatalogSnapshot(details.copy(manga = details.manga.copy(title = "Renamed there")), 30, 30)
        assertTrue(fixture.repository.updateSnapshot(checkNotNull(entry.binding), entry.membershipRevision, renamedThere))
        val current = checkNotNull(fixture.repository.entryById(entry.libraryId))
        fixture.repository.editMetadata(entry.libraryId, current.metadata.revision, WorkMetadataEdit("Edited here", null, emptyList()))
        migrate(entry, "Named by the new source")
        assertTrue(store.waiting().isEmpty(), "renaming a work asks for nothing")
        assertFalse(folders.unite())
        assertEquals(setOf(folder.name), folders())
        // New chapters go to it with the same series, so other programs keep one work.
        assertEquals(folder, folders.place(entry.libraryId, MangaIdentity("other", "m2"), "Whatever"))
        assertEquals("Solo", folder.series)
        assertTrue(readable("job-1"))
    }

    @Test
    fun `what the disk refuses waits and is tried again until the list is empty`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        val failing = AtomicBoolean(true)
        val tries = AtomicInteger()
        val disk = LocalWorkFolderFiles(fixture.downloads)
        val files =
            object : WorkFolderFiles by disk {
                override fun move(
                    chapter: DownloadedChapter,
                    folder: String,
                ): ChapterMove {
                    tries.incrementAndGet()
                    return if (failing.get()) throw IOException("busy") else disk.move(chapter, folder)
                }
            }
        service(files, retryMillis = 10).use { folders ->
            folders.start()
            until { tries.get() > 2 }
            assertTrue(readable("job-1"))
            failing.set(false)
            until { store.waiting().isEmpty() }
            assertEquals("Solo [${entry.libraryId}]", recorded("job-1").relativePath.split('/')[1])
            assertEquals(1, lines.count { it.startsWith("WARN") }, lines.toString())
            // Then nothing runs until an action leaves another chapter outside.
            val before = tries.get()
            Thread.sleep(100)
            assertEquals(before, tries.get())
            legacy("job-2", null, "manga-Other-22222222", chapterId = "x1", title = "Other", mangaId = "outside")
            fixture.work("Other", "outside", listOf(fixture.chapter("x1", "1", mangaId = "outside")))
            until { store.waiting().isEmpty() }
            assertTrue(readable("job-2"))
            assertTrue(folders().any { it.startsWith("Other [mh-") }, folders().toString())
        }
    }

    @Test
    fun `an interrupted pass goes on from what is left`() {
        val entry = fixture.work("Solo", "manga", chapters(2, 1))
        legacy("job-1", entry, "manga-Solo-11111111", chapterId = "c1", title = "Solo", createdAt = 2)
        legacy("job-2", entry, "manga-Solo-22222222", chapterId = "c2", title = "Solo", createdAt = 1)
        val disk = LocalWorkFolderFiles(fixture.downloads)
        lateinit var folders: WorkFolderService
        folders =
            service(
                object : WorkFolderFiles by disk {
                    override fun removeEmpty(name: String) {
                        disk.removeEmpty(name)
                        folders.stop()
                    }
                },
            )
        folders.unite()
        assertEquals(listOf("job-2"), store.waiting().map { it.id })
        assertTrue(readable("job-1") && readable("job-2"))
        service().unite()
        assertTrue(store.waiting().isEmpty())
        assertEquals(setOf("Solo [${entry.libraryId}]"), folders())
    }

    @Test
    fun `without the volume nothing is decided and a chapter without files leaves the list`() {
        val entry = fixture.work("Solo", "manga", chapters(2, 1))
        legacy("job-1", entry, "manga-Solo-11111111", chapterId = "c1", title = "Solo")
        val away = fixture.downloads.resolveSibling("away")
        Files.move(library, away)
        assertTrue(service().unite())
        assertEquals(1, store.waiting().size)
        Files.move(away, library)
        Files.walk(library.resolve("manga-Solo-11111111")).use { it.sorted(Comparator.reverseOrder()).toList() }.forEach(Files::delete)
        Files.createDirectories(library.resolve("somebody else's"))
        assertFalse(service().unite())
        assertTrue(store.waiting().isEmpty())
        assertEquals(1, lines.count { "has no files" in it })
    }

    @Test
    fun `chapters of another name take the series of the folder when they join it, once`() {
        val entry = fixture.work("Solo", "manga", chapters(2, 1))
        val job = fixture.download(entry, checkNotNull(entry.chapter("c1")).chapter).id
        val before = published(job)
        val first = recorded(job)
        // As an earlier version left it: another folder and another name.
        assertTrue(fixture.repository.retitled(job, first.relativePath, "Old name", first.bytes))
        store.create(WorkFolder(WorkFolderOwner.Library(entry.libraryId), "Only I [${entry.libraryId}]", "Only I"))
        fixture.repository.register(recorded(job))
        assertFalse(service().unite())
        val output = fixture.downloads.resolve(recorded(job).relativePath)
        assertEquals("Only I [${entry.libraryId}]", output.parent.fileName.toString())
        assertEquals("Only I", recorded(job).mangaTitle)
        assertTrue("<Series>Only I</Series>" in comicInfo(output))
        assertEquals(ChapterOutputFiles(fixture.downloads).size(output), recorded(job).bytes)
        assertEquals(before, published(job))
        assertTrue(store.waiting().isEmpty())
    }

    private fun until(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out: $lines" }
            Thread.sleep(5)
        }
    }

    @Test
    fun `a work without a record takes the folder that already has its id`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        Files.createDirectories(library.resolve("Copied from another server [${entry.libraryId}]"))
        val folder = service().place(entry.libraryId, checkNotNull(entry.binding), "x")
        assertEquals("Copied from another server [${entry.libraryId}]", folder.name)
        assertEquals("Solo", folder.series)
        assertEquals(folder.name, service().nameFor(entry.libraryId, "Anything"))
    }

    @Test
    fun `the provisional folder of a work outside the library becomes the work's`() {
        val folders = service()
        val work = MangaIdentity("source", "manga")
        val provisional = folders.place(null, work, "Solo")
        assertEquals(WorkFolderOwner.Source(work), provisional.owner)
        legacy("job-1", null, provisional.name, chapterId = "c1", title = "Solo")
        val entry = fixture.work("Solo", "manga", chapters(1))
        folders.unite()
        assertEquals(setOf("Solo [${entry.libraryId}]"), folders())
        assertTrue(readable("job-1"))
        assertEquals(entry.libraryId, recorded("job-1").libraryId)
        assertEquals(1, store.folders().size)
    }

    @Test
    fun `migrating to a work downloaded outside the library joins its chapters`() {
        val folders = service()
        val outside = folders.place(null, MangaIdentity("other", "m2"), "There").name
        val identity = mapOf("sourceId" to "other", "mangaId" to "m2", "chapterId" to "o3")
        val path = outputs.write("job-9", chapter = identity, work = outside)
        fixture.repository.register(DownloadedOutputs.chapter("job-9", path, "o3", sourceId = "other", mangaId = "m2"))
        val entry = fixture.work("Solo", "manga", chapters(1))
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        folders.unite()
        migrate(entry, "Solo")
        folders.unite()
        assertEquals(setOf("Solo [${entry.libraryId}]"), folders())
        assertEquals(entry.libraryId, recorded("job-9").libraryId)
        assertTrue(readable("job-1") && readable("job-9"))
    }

    @Test
    fun `a migrated work reads its downloads by number, in the same folder, until they are downloaded again`() {
        val entry = fixture.work("Solo", "manga", chapters(2, 1))
        val folders = service()
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        legacy("job-2", entry, "manga-Solo-22222222", chapterId = "c2", title = "Solo")
        val migrated = migrate(entry, "Solo", numbers = listOf(1, 3))
        val key = migrated.chapter("o1")?.key
        assertEquals(entry.chapter("c1")?.key, key)
        assertEquals(key, recorded("job-1").chapterKey)
        // The number the new source does not have keeps its file and its public id.
        assertEquals(entry.chapter("c2")?.key, recorded("job-2").chapterKey)
        folders.unite()

        val folder = folders.place(entry.libraryId, MangaIdentity("other", "m2"), "x")
        val identity = mapOf("sourceId" to "other", "mangaId" to "m2", "chapterId" to "o1")
        val path = outputs.write("job-9", chapter = identity, work = folder.name)
        val again = DownloadedOutputs.chapter("job-9", path, "o1", libraryId = entry.libraryId, sourceId = "other", mangaId = "m2")
        assertEquals(
            listOf("job-1"),
            fixture.repository
                .register(again)
                .replaced
                .map { it.id },
        )
        fixture.removals.run()
        assertEquals(setOf("Solo [${entry.libraryId}]"), folders())
        assertEquals(setOf("job-2", "job-9"), fixture.repository.all().mapTo(mutableSetOf()) { it.id })
        val files =
            Files.list(library.resolve("Solo [${entry.libraryId}]")).use { list ->
                list.map { it.fileName.toString() }.toList().toSet()
            }
        assertEquals(setOf("chapter-c-job-2", "chapter-c-job-9"), files)
    }

    @Test
    fun `an import goes to the folder of the work after a migration`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        val folders = service()
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        folders.unite()
        val migrated = migrate(entry, "Solo")
        val adoption =
            ChapterAdoptionService(
                fixture.repository,
                fixture.repository,
                fixture.port,
                fixture.reader,
                fixture.guard,
                folders = folders,
            )
        val session =
            fixture
                .service()
                .start(fixture.user("curator"))
                .session.id
        val item = fixture.stagedArchive(session)
        adoption.adopt(migrated, checkNotNull(migrated.chapter("o2")), session, item, "import-1", replace = false)
        assertEquals("library/Solo [${entry.libraryId}]", recorded("import-1").relativePath.substringBeforeLast('/'))
        assertEquals(setOf("Solo [${entry.libraryId}]"), folders())
    }

    /** The public id and content version the reading API gives the chapter of download [id]. */
    private fun published(id: String): Pair<String, String> {
        val chapter = recorded(id)
        val images = checkNotNull(fixture.reader.images(chapter))
        val served = images.map { ServedImageEncoding(it.contentType, "") }
        return ReadableChapters.encode(checkNotNull(chapter.libraryId), chapter.group) to ReadableChapters.version(chapter, images, served)
    }

    private fun comicInfo(output: Path): String =
        if (Files.isDirectory(output)) {
            Files.readString(output.resolve("ComicInfo.xml"))
        } else {
            ZipFile(output.toFile()).use { zip ->
                zip.getInputStream(zip.getEntry("ComicInfo.xml")).readAllBytes().toString(Charsets.UTF_8)
            }
        }

    /** A received CBZ of one image, ready to be adopted. */
    private fun ChapterImportFixture.stagedArchive(session: String): StagedImportItem {
        val archive = ChapterImportFixture.zip(listOf("1.png" to ChapterImportFixture.png(20, 20, seed = 3)))
        val received = imports.receive(session, "Cap. 2.cbz", archive.inputStream(), 1L shl 20)
        return StagedImportItem(received.path, ImportItemKind.ARCHIVE, received.bytes)
    }
}
