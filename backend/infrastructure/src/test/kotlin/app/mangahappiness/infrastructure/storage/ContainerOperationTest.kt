package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.ContainerConversionResult
import app.mangahappiness.application.ports.ChapterOutputRewrite
import app.mangahappiness.application.services.ChapterMaintenanceAdministration
import app.mangahappiness.application.services.ChapterMaintenanceService
import app.mangahappiness.application.services.ContainerOperation
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceOutcome
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The container conversion of a run's chapters, through the maintenance service and
 * [ContainerOperation], over real outputs, the real rewriter and the conditional update of the
 * downloaded chapter store.
 */
@WithPersistence
class ContainerOperationTest {
    @TempDir lateinit var directory: Path

    private inner class Context(
        /** Sees each file written into a new output, by name, and may throw to fail its copy. */
        archiveEntry: (String) -> Unit = {},
        busy: () -> Boolean = { false },
        root: Path = directory,
    ) {
        val fixture = RewriteFixture(root)
        val store = fixture.database.bean<ChapterMaintenanceStore>()
        val categories = fixture.database.bean<CategoryStore>()
        val log = ImageFormatOperationTest.RecordingLog()
        private val rewriter = fixture.rewriter(archiveEntry = archiveEntry)

        /** How many times the operation asked the rewriter to convert a chapter. */
        val conversions = AtomicInteger()
        private val counted =
            object : ChapterOutputRewrite by rewriter {
                override fun convertContainer(
                    chapter: DownloadedChapter,
                    target: OutputFormat,
                    progress: (done: Int, total: Int) -> Unit,
                    cancelled: () -> Boolean,
                    commit: (relativePath: String, bytes: Long) -> Boolean,
                ): ContainerConversionResult {
                    conversions.incrementAndGet()
                    return rewriter.convertContainer(chapter, target, progress, cancelled, commit)
                }
            }
        val service =
            ChapterMaintenanceService(
                store,
                fixture.repository,
                mapOf(ChapterMaintenanceKind.CONTAINER to ContainerOperation(fixture.repository, counted)),
                busy,
                log,
                { 1_000 },
                processingPollMillis = 5,
            )
        val administration = ChapterMaintenanceAdministration(store, service)

        /** Admits work [mangaId] of the fixture's source to the server library, in [categoryIds]. */
        fun work(
            mangaId: String,
            vararg categoryIds: String,
        ) {
            val entry =
                libraryRepository(fixture.database).add(
                    CatalogSnapshot(MangaDetails(Manga(SourceReference("source", mangaId, "{}"), "Title"), emptyList(), "r"), 1),
                )
            categories.assign(entry.libraryId, categoryIds.toSet())
        }

        /**
         * An imported downloaded chapter [id]: a folder of [pages] PNG images written as the import
         * promotes it, registered with origin `IMPORTED` and no library work.
         */
        fun imported(
            id: String,
            pages: Int = 2,
        ): DownloadedChapter {
            val relative = "library/manga-imported-12345678/chapter-c-$id"
            val folder = Files.createDirectories(fixture.downloads.resolve(relative))
            val images = (0 until pages).map { "%06d__%06d.png".format(it + 1, 1) to TestImages.png(10, 12 + it, it + 1) }
            images.forEach { (name, bytes) -> Files.write(folder.resolve(name), bytes) }
            val manifest =
                mapOf(
                    "version" to 1,
                    "downloadId" to id,
                    "sourcePageCount" to pages,
                    "outputFileCount" to pages,
                    "options" to mapOf("saveAsCbz" to false, "splitTallImages" to false, "splitTargetHeightPx" to 4096),
                    "sourceChecksums" to images.map { DownloadedOutputs.sha256(it.second) },
                    "files" to
                        images.mapIndexed { page, (name, bytes) ->
                            mapOf(
                                "page" to page,
                                "part" to 0,
                                "name" to name,
                                "bytes" to bytes.size,
                                "checksum" to DownloadedOutputs.sha256(bytes),
                            )
                        },
                    "warnings" to emptyList<String>(),
                )
            Files.write(folder.resolve("manifest.json"), JsonValues.encode(manifest).toByteArray())
            return fixture.repository
                .register(
                    DownloadedOutputs
                        .chapter(id, relative, chapterId = "c-$id", mangaId = "imported-$id", origin = DownloadOrigin.IMPORTED)
                        .copy(fileCount = pages),
                ).chapter
        }

        /** Starts a conversion to [target] over [categoryIds] and runs it to its end on this thread. */
        fun convert(
            target: String,
            vararg categoryIds: String,
        ): ChapterMaintenanceRun {
            administration.startContainer(target, categoryIds.toList(), "admin")
            service.runActive { false }
            return checkNotNull(store.current(ChapterMaintenanceKind.CONTAINER))
        }

        fun outcomes(run: ChapterMaintenanceRun): Map<String, ChapterMaintenanceOutcome> =
            store.items(run.id).associate { it.downloadId to it.outcome }

        fun record(chapter: DownloadedChapter): DownloadedChapter = checkNotNull(fixture.repository.downloaded(chapter.id))

        /**
         * Checks that [chapter] now lives in [target]: the record names the same name with `.cbz`
         * added or removed, in that format and with the size of the new output, which is served with
         * the same images; the old output is gone.
         */
        fun converted(
            chapter: DownloadedChapter,
            target: OutputFormat,
            images: Map<String, ByteArray>,
        ) {
            val moved = record(chapter)
            assertEquals(target, moved.format)
            assertEquals(fixture.counterpart(chapter), moved.relativePath)
            assertEquals(
                chapter.copy(relativePath = moved.relativePath, format = target, bytes = moved.bytes),
                moved,
                "only the path, format and size change",
            )
            assertEquals(ChapterOutputFiles(fixture.downloads).size(fixture.output(moved)), moved.bytes)
            assertEquals(target == OutputFormat.CBZ, Files.isRegularFile(fixture.output(moved)))
            assertFalse(Files.exists(fixture.output(chapter)), "the old output is gone")
            for ((name, bytes) in images) assertArrayEquals(bytes, fixture.bytes(moved, name), name)
            assertEquals(images.size, fixture.served(moved)?.size)
        }

        /** The bytes of every image of [chapter]'s output, by name. */
        fun images(chapter: DownloadedChapter): Map<String, ByteArray> =
            (fixture.manifest(chapter)["files"] as JsonArray)
                .map { scalar((it as JsonObject)["name"]) }
                .associateWith { fixture.bytes(chapter, it) }
    }

    @Test
    fun `Folder to CBZ - same images in order, record moved and resized, one INFO line`() {
        val context = Context()
        val chapter = context.fixture.download("folder", cbz = false)
        val images = context.images(chapter)
        val previous = ChapterOutputFiles(context.fixture.downloads).size(context.fixture.output(chapter))
        val run = context.convert("CBZ")
        assertEquals(ChapterMaintenanceState.COMPLETED, run.state)
        assertEquals(listOf(1, 0, 0, 0), listOf(run.converted, run.already, run.failed, run.remaining))
        context.converted(chapter, OutputFormat.CBZ, images)
        val moved = context.record(chapter)
        assertEquals(images.keys.toList() + ComicInfoWriter.NAME + ChapterOutputFiles.MANIFEST, context.fixture.names(moved))
        assertTrue(context.fixture.leftovers().isEmpty())
        assertEquals(
            listOf(
                "Container conversion: download ${chapter.id} (work \"Title\", chapter \"Chapter folder\") converted from FOLDER to CBZ, " +
                    "3 files, $previous -> ${moved.bytes} bytes",
            ),
            context.log.of("INFO"),
        )
        assertTrue(context.log.of("WARN").isEmpty())
    }

    @Test
    fun `CBZ to folder - same images, ComicInfo and manifest in a folder of the same name, record moved and resized`() {
        val context = Context()
        val chapter = context.fixture.download("archive", cbz = true)
        val images = context.images(chapter)
        val comicInfo = context.fixture.bytes(chapter, ComicInfoWriter.NAME)
        val run = context.convert("folder")
        assertEquals(listOf(1, 0, 0, 0), listOf(run.converted, run.already, run.failed, run.remaining))
        context.converted(chapter, OutputFormat.FOLDER, images)
        val moved = context.record(chapter)
        assertEquals(chapter.relativePath.removeSuffix(".cbz"), moved.relativePath)
        assertArrayEquals(comicInfo, context.fixture.bytes(moved, ComicInfoWriter.NAME))
        assertEquals(
            (images.keys + ComicInfoWriter.NAME + ChapterOutputFiles.MANIFEST).sorted(),
            context.fixture.names(moved),
        )
        val line = context.log.of("INFO").single()
        assertTrue("converted from CBZ to FOLDER, 3 files" in line, line)
        assertTrue(context.fixture.leftovers().isEmpty())
    }

    @Test
    fun `CBZ chapter in a conversion to CBZ - the file is not touched, it counts as already and nothing is logged`() {
        val context = Context()
        val chapter = context.fixture.download("same", cbz = true)
        val output = context.fixture.output(chapter)
        val modified = FileTime.fromMillis(1_000_000)
        Files.setLastModifiedTime(output, modified)
        val before = context.fixture.snapshot(chapter)
        val run = context.convert("CBZ")
        assertEquals(listOf(0, 1, 0, 0), listOf(run.converted, run.already, run.failed, run.remaining))
        assertEquals(ChapterMaintenanceOutcome.ALREADY, context.outcomes(run)[chapter.id])
        assertEquals(0, context.conversions.get(), "the rewriter is never asked")
        assertEquals(before, context.fixture.snapshot(chapter))
        assertEquals(modified, Files.getLastModifiedTime(output))
        assertEquals(chapter, context.record(chapter))
        assertTrue(context.log.records.isEmpty(), "Chapter already in the target: no log line")
    }

    @Test
    fun `Chapter already in the target - no log line, while the other chapter of the run gets exactly one`() {
        val context = Context()
        val folder = context.fixture.download("already", cbz = false)
        val moving = context.fixture.download("moving", cbz = true)
        val run = context.convert("FOLDER")
        assertEquals(listOf(1, 1, 0, 0), listOf(run.converted, run.already, run.failed, run.remaining))
        assertEquals(folder, context.record(folder))
        assertEquals(1, context.log.records.size, context.log.records.toString())
        assertTrue("download ${moving.id}" in context.log.of("INFO").single())
    }

    @Test
    fun `All categories - every downloaded chapter is converted, imported ones and those outside the library included`() {
        val context = Context()
        val collection = context.categories.create("Coleção")
        val downloaded = context.fixture.download("in-library", cbz = false, mangaId = "kept")
        val outside = context.fixture.download("outside", cbz = false, mangaId = "outside")
        val imported = context.imported("imported")
        context.work("kept", collection.id)
        val inLibrary = context.record(downloaded)
        assertTrue(inLibrary.libraryId != null, "linked to its server work")
        val images = listOf(inLibrary, outside, imported).associateWith { context.images(it) }
        val run = context.convert("CBZ")
        assertEquals(emptyList<String>(), run.categoryIds)
        assertEquals(listOf(3, 0, 0, 0), listOf(run.total, run.already, run.failed, run.remaining))
        for ((chapter, bytes) in images) context.converted(chapter, OutputFormat.CBZ, bytes)
        assertEquals(DownloadOrigin.IMPORTED, context.record(imported).origin)
        assertEquals(3, context.log.of("INFO").size)
    }

    @Test
    fun `Selected categories - only chapters of server works in a chosen category are converted`() {
        val context = Context()
        val collection = context.categories.create("Coleção")
        val other = context.categories.create("Outras")
        val downloads =
            listOf("chosen", "elsewhere", "outside").map { context.fixture.download(it, cbz = false, mangaId = it) }
        val imported = context.imported("imported")
        context.work("chosen", collection.id)
        context.work("elsewhere", other.id)
        val (chosen, elsewhere, outside) = downloads.map(context::record)
        val images = context.images(chosen)
        val untouched = listOf(elsewhere, outside, imported).associateWith { context.fixture.snapshot(it) }
        val run = context.convert("CBZ", collection.id)
        assertEquals(listOf(collection.id), run.categoryIds)
        assertEquals(listOf(1, 1), listOf(run.total, run.converted))
        assertEquals(setOf(chosen.id), context.outcomes(run).keys)
        context.converted(chosen, OutputFormat.CBZ, images)
        for ((chapter, snapshot) in untouched) {
            assertEquals(chapter, context.record(chapter))
            assertEquals(snapshot, context.fixture.snapshot(chapter))
        }
    }

    @Test
    fun `Copy of one image fails - the chapter stays in its container, counts as failed with one WARN and the run goes on`() {
        for (cbz in listOf(false, true)) {
            var failing: String? = null
            lateinit var context: Context
            context =
                Context(
                    archiveEntry = {
                        val current = context.service.progress()
                        // The copy of the chapter's second image fails.
                        if (current != null && current.downloadId == failing && current.filesDone == 1) throw IOException("disk full")
                    },
                    root = Files.createDirectories(directory.resolve("copy-$cbz")),
                )
            val chapter = context.fixture.download("copy-$cbz", cbz).also { failing = it.id }
            val next = context.fixture.download("next-$cbz", cbz)
            val nextImages = context.images(next)
            val original = context.fixture.snapshot(chapter)
            val target = if (cbz) OutputFormat.FOLDER else OutputFormat.CBZ
            val run = context.convert(target.name)
            assertEquals(ChapterMaintenanceState.COMPLETED, run.state)
            assertEquals(listOf(1, 0, 1, 0), listOf(run.converted, run.already, run.failed, run.remaining))
            val item = context.store.items(run.id).single { it.downloadId == chapter.id }
            assertEquals(ChapterMaintenanceOutcome.FAILED, item.outcome)
            assertEquals(ChapterMaintenanceService.STORAGE_UNAVAILABLE, item.code)
            assertEquals(chapter, context.record(chapter))
            assertEquals(original, context.fixture.snapshot(chapter))
            assertEquals(3, context.fixture.served(chapter)?.size)
            assertFalse(Files.exists(context.fixture.downloads.resolve(context.fixture.counterpart(chapter))))
            assertTrue(context.fixture.leftovers().isEmpty(), "no partial files")
            context.converted(next, target, nextImages)
            val warning = context.log.of("WARN").single()
            assertTrue(
                warning.startsWith("Container conversion: download ${chapter.id}") &&
                    ChapterMaintenanceService.STORAGE_UNAVAILABLE in warning,
                warning,
            )
            assertFalse("library/" in warning || context.fixture.downloads.toString() in warning, warning)
            assertEquals(1, context.log.of("INFO").size)
        }
    }

    @Test
    fun `Cancel in the middle - converted chapters stay converted, the one in progress keeps its original, the rest are untouched`() {
        lateinit var context: Context
        lateinit var chapters: List<DownloadedChapter>
        context =
            Context(archiveEntry = { _ ->
                if (context.service.progress()?.downloadId == chapters[3].id) context.administration.cancel()
            })
        chapters = (1..6).map { context.fixture.download("c$it", cbz = false) }
        val images = chapters.take(3).associateWith { context.images(it) }
        val untouched = chapters.drop(3).associateWith { context.fixture.snapshot(it) }
        val run = context.convert("CBZ")
        assertEquals(ChapterMaintenanceState.CANCELLED, run.state)
        assertEquals(listOf(3, 0, 0, 3), listOf(run.converted, run.already, run.failed, run.remaining))
        for ((chapter, bytes) in images) context.converted(chapter, OutputFormat.CBZ, bytes)
        for ((chapter, snapshot) in untouched) {
            assertEquals(chapter, context.record(chapter))
            assertEquals(snapshot, context.fixture.snapshot(chapter))
            assertFalse(Files.exists(context.fixture.downloads.resolve(context.fixture.counterpart(chapter))))
        }
        assertEquals(
            List(3) { ChapterMaintenanceOutcome.CONVERTED } + List(3) { ChapterMaintenanceOutcome.PENDING },
            context.store.items(run.id).map { it.outcome },
        )
        assertEquals(4, context.conversions.get(), "nothing after the chapter in progress was touched")
        assertTrue(context.fixture.leftovers().isEmpty())
        assertTrue(context.log.of("WARN").isEmpty(), "a cancelled chapter is not a failure")
        assertEquals(3, context.log.of("INFO").size)
    }

    @Test
    fun `Chapter of 30 pages converted - exactly one INFO line, without paths, and progress per file`() {
        lateinit var context: Context
        val seen = mutableListOf<Pair<Int, Int>>()
        context =
            Context(archiveEntry = { _ ->
                context.service.progress()?.let { seen += it.filesDone to it.filesTotal }
            })
        val chapter = context.fixture.download("thirty", cbz = false, pages = 30)
        val run = context.convert("CBZ")
        assertEquals(1, run.converted)
        assertEquals(1, context.log.records.size, context.log.records.toString())
        val line = context.log.of("INFO").single()
        for (part in listOf(
            "Container conversion",
            "download ${chapter.id}",
            "Title",
            "Chapter thirty",
            "from FOLDER to CBZ",
            "30 files",
            " -> ",
        )) {
            assertTrue(part in line, "$part in $line")
        }
        assertFalse(context.fixture.downloads.toString() in line || "library/" in line || ".processing" in line || ".cbz" in line, line)
        // Each image written moves the chapter's file bar by one, out of the manifest's 30.
        assertEquals((0 until 30).toList(), seen.map { it.first }.filter { it < 30 }.distinct())
        assertTrue(seen.filter { it.first > 0 }.all { it.second == 30 }, seen.toString())
        assertEquals(30, context.fixture.served(context.record(chapter))?.size)
    }

    @Test
    fun `Download waiting to be processed - the conversion waits while download processing is busy`() {
        val busy = AtomicBoolean(true)
        val context = Context(busy = busy::get)
        val chapter = context.fixture.download("waiting", cbz = false)
        context.administration.startContainer("CBZ", emptyList(), null)
        val worker = thread { context.service.runActive { false } }
        Thread.sleep(100)
        assertEquals(0, context.conversions.get(), "nothing converts while processing is busy")
        assertEquals(chapter, context.record(chapter))
        assertEquals(ChapterMaintenanceState.RUNNING, context.store.current(ChapterMaintenanceKind.CONTAINER)?.state)
        busy.set(false)
        worker.join(5_000)
        assertFalse(worker.isAlive)
        assertEquals(ChapterMaintenanceState.COMPLETED, context.store.current(ChapterMaintenanceKind.CONTAINER)?.state)
        assertEquals(OutputFormat.CBZ, context.record(chapter).format)
    }

    @Test
    fun `Chapter downloaded during the run - it does not enter the run and stays in the container it was downloaded in`() {
        lateinit var context: Context
        var late: DownloadedChapter? = null
        context =
            Context(archiveEntry = { _ ->
                if (late == null) late = context.fixture.download("late", cbz = false)
            })
        val first = context.fixture.download("first", cbz = false)
        val run = context.convert("CBZ")
        val downloaded = checkNotNull(late)
        assertEquals(listOf(1, 1, 0), listOf(run.total, run.converted, run.remaining))
        assertEquals(setOf(first.id), context.outcomes(run).keys)
        assertEquals(OutputFormat.CBZ, context.record(first).format)
        assertEquals(downloaded, context.record(downloaded))
        assertEquals(OutputFormat.FOLDER, context.record(downloaded).format)
        assertTrue(Files.isDirectory(context.fixture.output(downloaded)))
    }

    @Test
    fun `Restart during a run - a new service resumes the same remaining chapters with the same target`() {
        val stop = AtomicBoolean(false)
        lateinit var context: Context
        lateinit var chapters: List<DownloadedChapter>
        context =
            Context(archiveEntry = { _ ->
                if (context.service.progress()?.downloadId == chapters[2].id) stop.set(true)
            })
        chapters = (1..5).map { context.fixture.download("r$it", cbz = true) }
        val images = chapters.associateWith { context.images(it) }
        val started = context.administration.startContainer("FOLDER", emptyList(), null)
        context.service.runActive(stop::get)
        val stopped = checkNotNull(context.store.current(ChapterMaintenanceKind.CONTAINER))
        assertEquals(ChapterMaintenanceState.RUNNING, stopped.state, "a stop leaves the run running")
        assertEquals(listOf(2, 3), listOf(stopped.converted, stopped.remaining))
        assertEquals(chapters[2], context.record(chapters[2]), "the interrupted chapter keeps its original")
        assertTrue(context.fixture.leftovers().isEmpty())

        // The next start: a new service over the same store finishes the same chapters with the same target.
        val resumed =
            ChapterMaintenanceService(
                context.store,
                context.fixture.repository,
                mapOf(ChapterMaintenanceKind.CONTAINER to ContainerOperation(context.fixture.repository, context.fixture.rewriter())),
                { false },
            )
        resumed.runActive { false }
        val run = checkNotNull(context.store.current(ChapterMaintenanceKind.CONTAINER))
        assertEquals(started.id, run.id)
        assertEquals(ChapterMaintenanceTask.Container(OutputFormat.FOLDER), run.task)
        assertEquals(ChapterMaintenanceState.COMPLETED, run.state)
        assertEquals(listOf(5, 0, 0, 0), listOf(run.converted, run.already, run.failed, run.remaining))
        for ((chapter, bytes) in images) context.converted(chapter, OutputFormat.FOLDER, bytes)
    }

    @Test
    fun `Restart while cancelling - the next start ends it cancelled without processing more chapters`() {
        val context = Context()
        val chapters = (1..3).map { context.fixture.download("k$it", cbz = false) }
        val started = context.administration.startContainer("CBZ", emptyList(), null)
        assertEquals(ChapterMaintenanceState.CANCELLING, context.administration.cancel()?.state)
        // The process stopped here; the next one settles the run before its worker looks at it.
        val next =
            ChapterMaintenanceService(
                context.store,
                context.fixture.repository,
                mapOf(ChapterMaintenanceKind.CONTAINER to ContainerOperation(context.fixture.repository, context.fixture.rewriter())),
                { false },
            )
        assertEquals(started.id, next.settleCancelling()?.id)
        next.runActive { false }
        val run = checkNotNull(context.store.current(ChapterMaintenanceKind.CONTAINER))
        assertEquals(ChapterMaintenanceState.CANCELLED, run.state)
        assertEquals(listOf(0, 3), listOf(run.converted, run.remaining))
        for (chapter in chapters) assertEquals(chapter, context.record(chapter))
    }
}
