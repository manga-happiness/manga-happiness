package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.WorkLog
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
import app.mangahappiness.domain.models.download.WorkFolderOwner
import app.mangahappiness.domain.models.imports.ImportItemKind
import app.mangahappiness.domain.models.library.LibraryEntry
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

/** The one folder of each work: placement, renames, the unification of older folders and their recovery. */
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
        now: () -> Long = System::currentTimeMillis,
    ) = WorkFolderService(
        store,
        fixture.repository,
        files,
        fixture.guard,
        ChapterOutputRewriter(fixture.downloads, fixture.guard, fixture.repository::downloaded),
        log = log,
        now = now,
    )

    private fun WorkFolderService.settleAll() {
        repeat(200) { if (!tick()) return }
        error("The folders never settled")
    }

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
        val first = folders.place(entry.libraryId, work, "ignored").use { it.folder }
        assertEquals("Solo [${entry.libraryId}]", first.name)
        migrate(entry, "Another name", keptTitle = "Solo")
        // The same folder serves the new source, named by the work and not by the download.
        assertEquals(first, folders.place(entry.libraryId, MangaIdentity("other", "m2"), "Whatever").use { it.folder })
        assertEquals(1, store.folders().size)
    }

    @Test
    fun `works with one name never share a folder`() {
        val a = fixture.work("Same", "a", emptyList())
        val b = fixture.work("Same", "b", emptyList())
        val folders = service()
        val names = listOf(a, b).map { entry -> folders.place(entry.libraryId, checkNotNull(entry.binding), "x").use { it.folder.name } }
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
        folders.settleAll()

        val folder = "Solo [${entry.libraryId}]"
        assertEquals(setOf(folder), folders())
        for ((index, chapter) in before.withIndex()) {
            val now = recorded(chapter.id)
            assertEquals(chapter.copy(relativePath = "library/$folder/${chapter.relativePath.substringAfterLast('/')}"), now)
            assertEquals(images[index], fixture.reader.images(now))
        }
        lines.clear()
        // A second start finds nothing to do.
        service().settleAll()
        assertTrue(lines.isEmpty(), lines.toString())
    }

    @Test
    fun `files the server did not register stay in the old folder`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        Files.writeString(library.resolve("manga-Solo-22222222/cover.jpg"), "mine")
        service().settleAll()
        assertTrue(readable("job-1"))
        assertEquals("mine", Files.readString(library.resolve("manga-Solo-22222222/cover.jpg")))
        assertEquals(setOf("Solo [${entry.libraryId}]", "manga-Solo-22222222"), folders())
    }

    @Test
    fun `a move interrupted before its record is finished by the next look at the chapter`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        val chapter = legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        val folders = service()
        val folder = folders.place(entry.libraryId, MangaIdentity("source", "manga"), "x").use { it.folder.name }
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
        service().settleAll()
        assertEquals(blocked, recorded("job-1"))
        assertTrue(readable("job-1"))
        assertEquals("library/$folder/chapter-c-job-2", recorded("job-2").relativePath)
        assertEquals("not ours", Files.readString(target.resolve("other.txt")))
        assertEquals(1, lines.count { "OCCUPIED" in it })
    }

    @Test
    fun `a failing move is tried again after a while and reported once`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        var failing = true
        val disk = LocalWorkFolderFiles(fixture.downloads)
        val files =
            object : WorkFolderFiles by disk {
                override fun move(
                    chapter: DownloadedChapter,
                    folder: String,
                ) = if (failing) throw IOException("busy") else disk.move(chapter, folder)
            }
        var clock = 1_000L
        val folders = service(files) { clock }
        folders.settleAll()
        assertTrue(readable("job-1"))
        clock += 60_000
        folders.settleAll()
        assertEquals(1, lines.count { it.startsWith("WARN") }, lines.toString())
        failing = false
        folders.settleAll()
        assertEquals("manga-Solo-22222222", recorded("job-1").relativePath.split('/')[1])
        clock += 60_000
        folders.settleAll()
        assertEquals("Solo [${entry.libraryId}]", recorded("job-1").relativePath.split('/')[1])
        assertTrue(readable("job-1"))
    }

    @Test
    fun `a migration that adopts another name renames the folder with every chapter in it`() {
        val entry = fixture.work("Solo", "manga", chapters(2, 1))
        val folders = service()
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        legacy("job-2", entry, "manga-Solo-22222222", chapterId = "c2", title = "Solo", cbz = true)
        folders.settleAll()
        val stale = recorded("job-1")

        migrate(entry, "Only I Level Up")
        folders.settleAll()
        val folder = "Only I Level Up [${entry.libraryId}]"
        assertEquals(setOf(folder), folders())
        assertEquals(listOf(folder, folder), listOf("job-1", "job-2").map { recorded(it).relativePath.split('/')[1] })
        assertTrue(readable("job-1") && readable("job-2"))
        // Whoever read the record before the rename still gets the pages.
        assertNotNull(CurrentChapterOutputReader(fixture.reader, folders::settle).open(stale, 0))
        assertNull(store.folder(WorkFolderOwner.Library(entry.libraryId))?.target)
    }

    @Test
    fun `removing a renamed work deletes its chapters, its folder and the record of it`() {
        val entry = fixture.work("Solo", "manga", chapters(2, 1))
        val folders = service()
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        legacy("job-2", entry, "manga-Solo-33333333", chapterId = "c2", title = "Solo")
        folders.settleAll()
        migrate(entry, "New")
        // Removed while the rename is pending: the removals follow the folder, whatever happens first.
        val removal = fixture.database.bean<ServerWorkRemovalStore>()
        assertNotNull(removal.begin(entry.libraryId))
        assertEquals(1, store.pending().size)
        folders.recover()
        removal.finish(entry.libraryId, emptySet())
        fixture.removals.run()
        assertEquals(emptySet<String>(), folders())
        assertTrue(store.folders().isEmpty() && fixture.repository.all().isEmpty())
    }

    @Test
    fun `outputs waiting for their removal follow a renamed folder`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        val folders = service()
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        folders.settleAll()
        val removals = fixture.database.bean<OutputRemovalStore>()
        assertTrue(fixture.repository.discard("job-1", "TEST"))
        val stale = removals.removals().single()
        migrate(entry, "New")
        folders.recover()
        // A removal read before the rename does not forget the file it did not find.
        removals.finish(stale)
        assertEquals("library/New [${entry.libraryId}]/chapter-c-job-1", removals.removals().single().relativePath)
        fixture.removals.run()
        assertEquals(emptySet<String>(), folders())
    }

    @Test
    fun `readers never miss a page while the folder is renamed again and again`() {
        val entry = fixture.work("Solo", "manga", chapters(2, 1))
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo", cbz = true)
        legacy("job-2", entry, "manga-Solo-22222222", chapterId = "c2", title = "Solo")
        var clock = 1_000L
        val folders = service { clock }
        folders.settleAll()
        val taken = listOf("job-1", "job-2").map(::recorded)
        val reader = CurrentChapterOutputReader(fixture.reader, folders::settle)
        val stop = AtomicBoolean()
        val reads = AtomicInteger()
        val failures = ConcurrentLinkedQueue<String>()
        val threads =
            taken.map { chapter ->
                thread {
                    while (!stop.get()) {
                        try {
                            // The record taken before every rename, as a reading keeps it.
                            val content = reader.open(chapter, 0)
                            if (content == null) failures += "missing ${chapter.id}" else content.input.use { it.readAllBytes() }
                            if (reader.images(chapter)?.size != 1) failures += "no images ${chapter.id}"
                            reads.incrementAndGet()
                        } catch (failure: Exception) {
                            failures += failure.toString()
                        }
                        // Leaves the file closed now and then, which Windows needs to rename its folder.
                        Thread.sleep(1)
                    }
                }
            }
        repeat(20) { round ->
            val title = "Name $round"
            fixture.database.write { WorkFolderRecords.retitle(entry.libraryId, title) }
            val deadline = System.nanoTime() + 10_000_000_000
            while (folders() != setOf("$title [${entry.libraryId}]") && System.nanoTime() < deadline) {
                clock += 60_000
                folders.recover()
            }
            assertEquals(setOf("$title [${entry.libraryId}]"), folders())
            // Readings overlap each rename without a new one overtaking them over and over.
            val seen = reads.get()
            while (reads.get() < seen + 4 && failures.isEmpty()) Thread.sleep(1)
        }
        stop.set(true)
        threads.forEach(Thread::join)
        assertEquals(emptyList<String>(), failures.toList().distinct())
        assertTrue(reads.get() > 20, "$reads reads")
    }

    @Test
    fun `a source that renames the work does not rename its folder`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        val folders = service()
        val before = folders.place(entry.libraryId, checkNotNull(entry.binding), "x").use { it.folder }
        val details = entry.snapshot.details
        assertTrue(
            fixture.repository.updateSnapshot(
                checkNotNull(entry.binding),
                entry.membershipRevision,
                CatalogSnapshot(details.copy(manga = details.manga.copy(title = "Renamed there")), 30, 30),
            ),
        )
        folders.settleAll()
        assertEquals(before, folders.place(entry.libraryId, checkNotNull(entry.binding), "x").use { it.folder })
        assertEquals("Solo", before.series)
    }

    @Test
    fun `a rename waits for the output being placed and for a rewrite in progress`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        var clock = 1_000L
        val folders = service { clock }
        folders.settleAll()
        val old = "Solo [${entry.libraryId}]"
        val placement = folders.place(entry.libraryId, checkNotNull(entry.binding), "x")
        migrate(entry, "New")
        folders.settleAll()
        assertEquals(setOf(old), folders())
        // Another output meanwhile goes to the same folder, never to a second one.
        assertEquals(old, folders.place(entry.libraryId, MangaIdentity("other", "m2"), "x").use { it.folder.name })
        placement.close()

        val rewrite = fixture.downloads.resolve(".processing/rewrite-job-1")
        Files.createDirectories(rewrite)
        clock += 60_000
        folders.settleAll()
        assertEquals(setOf(old), folders())
        Files.delete(rewrite)
        // The next output does the rename first.
        assertEquals("New [${entry.libraryId}]", folders.place(entry.libraryId, MangaIdentity("other", "m2"), "x").use { it.folder.name })
        assertEquals(setOf("New [${entry.libraryId}]"), folders())
        assertTrue(readable("job-1"))
    }

    @Test
    fun `a rename the disk refuses keeps the old name for everything`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        var failing = true
        val disk = LocalWorkFolderFiles(fixture.downloads)
        val files =
            object : WorkFolderFiles by disk {
                override fun rename(
                    from: String,
                    to: String,
                ) = if (failing) throw IOException("in use") else disk.rename(from, to)
            }
        var clock = 1_000L
        val folders = service(files) { clock }
        folders.settleAll()
        migrate(entry, "New")
        folders.settleAll()
        val old = "Solo [${entry.libraryId}]"
        assertEquals(old, folders.place(entry.libraryId, MangaIdentity("other", "m2"), "x").use { it.folder.name })
        assertTrue(readable("job-1"))
        failing = false
        clock += 60_000
        folders.settleAll()
        assertEquals(setOf("New [${entry.libraryId}]"), folders())
        assertTrue(readable("job-1"))
    }

    @Test
    fun `a stop between renaming the folder and its records is finished at startup`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        service().settleAll()
        migrate(entry, "New")
        Files.move(library.resolve("Solo [${entry.libraryId}]"), library.resolve("New [${entry.libraryId}]"))
        assertFalse(readable("job-1"))
        service().recover()
        assertTrue(readable("job-1"))
        assertEquals("New [${entry.libraryId}]", store.folder(WorkFolderOwner.Library(entry.libraryId))?.name)
    }

    @Test
    fun `a folder with another name on the disk gets its recorded name back`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        service().settleAll()
        // The database returned to a state from before a rename (an undone restore).
        Files.move(library.resolve("Solo [${entry.libraryId}]"), library.resolve("Later [${entry.libraryId}]"))
        service().recover()
        assertEquals(setOf("Solo [${entry.libraryId}]"), folders())
        assertTrue(readable("job-1"))
    }

    @Test
    fun `a work without a record takes the folder that already has its id`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        Files.createDirectories(library.resolve("Copied from another server [${entry.libraryId}]"))
        val folder = service().place(entry.libraryId, checkNotNull(entry.binding), "x").use { it.folder }
        assertEquals("Copied from another server [${entry.libraryId}]", folder.name)
        assertEquals("Solo", folder.series)
        assertEquals(folder.name, service().nameFor(entry.libraryId, "Anything"))
    }

    @Test
    fun `the provisional folder of a work outside the library becomes the work's`() {
        val folders = service()
        val work = MangaIdentity("source", "manga")
        val provisional = folders.place(null, work, "Solo").use { it.folder }
        assertEquals(WorkFolderOwner.Source(work), provisional.owner)
        legacy("job-1", null, provisional.name, chapterId = "c1", title = "Solo")
        val entry = fixture.work("Solo", "manga", chapters(1))
        folders.settleAll()
        assertEquals(setOf("Solo [${entry.libraryId}]"), folders())
        assertTrue(readable("job-1"))
        assertEquals(entry.libraryId, recorded("job-1").libraryId)
        assertEquals(1, store.folders().size)
    }

    @Test
    fun `migrating to a work downloaded outside the library joins its chapters`() {
        val folders = service()
        val outside = folders.place(null, MangaIdentity("other", "m2"), "There").use { it.folder.name }
        val identity = mapOf("sourceId" to "other", "mangaId" to "m2", "chapterId" to "o3")
        val path = outputs.write("job-9", chapter = identity, work = outside)
        fixture.repository.register(DownloadedOutputs.chapter("job-9", path, "o3", sourceId = "other", mangaId = "m2"))
        val entry = fixture.work("Solo", "manga", chapters(1))
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        folders.settleAll()
        migrate(entry, "Solo")
        folders.settleAll()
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
        folders.settleAll()

        val placement = folders.place(entry.libraryId, MangaIdentity("other", "m2"), "x")
        val identity = mapOf("sourceId" to "other", "mangaId" to "m2", "chapterId" to "o1")
        val path = outputs.write("job-9", chapter = identity, work = placement.folder.name)
        val again = DownloadedOutputs.chapter("job-9", path, "o1", libraryId = entry.libraryId, sourceId = "other", mangaId = "m2")
        assertEquals(
            listOf("job-1"),
            fixture.repository
                .register(again)
                .replaced
                .map { it.id },
        )
        placement.close()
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
    fun `the chapters of a renamed work take its name in their metadata, one at a time and again after a failure`() {
        val entry = fixture.work("Solo", "manga", chapters(2, 1))
        val jobs = listOf("c1", "c2").map { fixture.download(entry, checkNotNull(entry.chapter(it)).chapter).id }
        val rewriter = ChapterOutputRewriter(fixture.downloads, fixture.guard, fixture.repository::downloaded)
        var failing = true
        var busy = true
        var clock = 1_000L
        val folders =
            WorkFolderService(
                store,
                fixture.repository,
                LocalWorkFolderFiles(fixture.downloads),
                fixture.guard,
                object : ChapterOutputRewrite by rewriter {
                    override fun retitle(
                        chapter: DownloadedChapter,
                        series: String,
                        cancelled: () -> Boolean,
                    ) = if (failing) throw IOException("full") else rewriter.retitle(chapter, series, cancelled)
                },
                processing = { busy },
                log = log,
                now = { clock },
            )
        val before = jobs.map(::published)
        migrate(entry, "Only I", numbers = listOf(1, 2))
        repeat(5) { folders.tick() }
        // Downloads being processed go first.
        assertEquals(listOf("Solo", "Solo"), jobs.map { recorded(it).mangaTitle })
        busy = false
        folders.settleAll()
        assertEquals(listOf("Solo", "Solo"), jobs.map { recorded(it).mangaTitle })
        assertTrue(jobs.all(::readable))
        failing = false
        clock += 60_000
        folders.settleAll()
        assertEquals(listOf("Only I", "Only I"), jobs.map { recorded(it).mangaTitle })
        for (id in jobs) {
            val output = fixture.downloads.resolve(recorded(id).relativePath)
            assertTrue("<Series>Only I</Series>" in comicInfo(output))
            assertEquals(ChapterOutputFiles(fixture.downloads).size(output), recorded(id).bytes)
        }
        // Clients keep their ids and versions: nothing they read changed.
        assertEquals(before, jobs.map(::published))
    }

    @Test
    fun `an import goes to the folder of the work after a migration`() {
        val entry = fixture.work("Solo", "manga", chapters(1))
        val folders = service()
        legacy("job-1", entry, "manga-Solo-22222222", chapterId = "c1", title = "Solo")
        folders.settleAll()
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
