package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.ChapterMaintenanceProgress
import app.mangahappiness.application.models.ImageRegion
import app.mangahappiness.application.ports.ChapterOutputRewrite
import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.application.services.ChapterMaintenanceAdministration
import app.mangahappiness.application.services.ChapterMaintenanceService
import app.mangahappiness.application.services.ImageEncodingWriter
import app.mangahappiness.application.services.ImageFormatOperation
import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceOutcome
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/**
 * The image format conversion of a run's chapters, through the maintenance service, over real outputs,
 * the real rewriter and the header parsers, with an engine double that writes header-only JPEG, WebP
 * or PNG files of the source's size.
 */
@WithPersistence
class ImageFormatOperationTest {
    @TempDir lateinit var directory: Path

    /** The records the conversion logs, by level. */
    internal class RecordingLog : WorkLog {
        val records: MutableList<Pair<String, String>> = Collections.synchronizedList(mutableListOf())

        override fun <T> within(
            context: Map<String, String>,
            block: () -> T,
        ): T = block()

        override fun warn(message: String) {
            records += "WARN" to message
        }

        override fun info(message: String) {
            records += "INFO" to message
        }

        fun of(level: String): List<String> = records.filter { it.first == level }.map { it.second }
    }

    /** One image of a hand-written output: its source [page] and [part], extension and bytes. */
    private class Image(
        val page: Int,
        val part: Int,
        val extension: String,
        val bytes: ByteArray,
    ) {
        val name: String get() = "%06d__%06d.%s".format(page + 1, part + 1, extension)
    }

    private inner class Context(
        val engine: ImageEngine = FakeImageEngine(pages = ::frames),
        busy: () -> Boolean = { false },
    ) {
        val fixture = RewriteFixture(directory)
        val store = fixture.database.bean<ChapterMaintenanceStore>()
        val log = RecordingLog()
        val service =
            ChapterMaintenanceService(
                store,
                fixture.repository,
                mapOf(
                    ChapterMaintenanceKind.IMAGE_FORMAT to
                        ImageFormatOperation(fixture.repository, fixture.rewriter(), ImageEncodingWriter(engine, HeaderImageInspector())),
                ),
                busy,
                log,
                { 1_000 },
                processingPollMillis = 5,
            )
        val administration = ChapterMaintenanceAdministration(store, service)

        /** Writes, as a processor would, an output of [images] for downloaded chapter [id] and registers it. */
        fun output(
            id: String,
            images: List<Image>,
            cbz: Boolean = false,
        ): DownloadedChapter {
            val relative = "library/manga-work-12345678/chapter-c-$id${if (cbz) ".cbz" else ""}"
            val path = fixture.downloads.resolve(relative)
            Files.createDirectories(path.parent)
            val manifest =
                JsonValues
                    .encode(
                        mapOf(
                            "version" to 1,
                            "downloadId" to id,
                            "sourcePageCount" to images.map { it.page }.distinct().size,
                            "outputFileCount" to images.size,
                            "options" to mapOf("saveAsCbz" to cbz, "splitTallImages" to true, "splitTargetHeightPx" to 4096),
                            "sourceChecksums" to images.map { it.page }.distinct().map { "source-$it" },
                            "files" to
                                images.map {
                                    mapOf(
                                        "page" to it.page,
                                        "part" to it.part,
                                        "name" to it.name,
                                        "bytes" to it.bytes.size,
                                        "checksum" to DownloadedOutputs.sha256(it.bytes),
                                    )
                                },
                            "warnings" to emptyList<String>(),
                        ),
                    ).toByteArray()
            if (cbz) {
                ZipOutputStream(Files.newOutputStream(path)).use { zip ->
                    (images.map { it.name to it.bytes } + ("manifest.json" to manifest)).forEach { (name, bytes) ->
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(bytes)
                        zip.closeEntry()
                    }
                }
            } else {
                Files.createDirectories(path)
                images.forEach { Files.write(path.resolve(it.name), it.bytes) }
                Files.write(path.resolve("manifest.json"), manifest)
            }
            // The record counts the images as the manifest's `outputFileCount`, as a processor records it.
            return fixture.repository
                .register(
                    DownloadedOutputs
                        .chapter(id, relative, chapterId = "c-$id", sourceId = "source", mangaId = "manga-$id")
                        .copy(fileCount = images.size),
                ).chapter
        }

        /** Starts a conversion to [format] from [sources] (every format when null) and runs it to its end on this thread. */
        fun convert(
            format: String,
            quality: Int? = 80,
            sources: List<String>? = null,
        ): ChapterMaintenanceRun {
            administration.startImageFormat(format, quality, emptyList(), "admin", sources)
            service.runActive { false }
            return checkNotNull(store.current(ChapterMaintenanceKind.IMAGE_FORMAT))
        }

        fun outcome(id: String): ChapterMaintenanceOutcome =
            store.items(checkNotNull(store.current(ChapterMaintenanceKind.IMAGE_FORMAT)).id).single { it.downloadId == id }.outcome

        fun names(chapter: DownloadedChapter): List<String> = fixture.names(chapter).filter { it != "manifest.json" }

        fun manifestNames(chapter: DownloadedChapter): List<String> =
            (fixture.manifest(chapter)["files"] as JsonArray).map { (it as JsonObject)["name"]!!.jsonPrimitive.content }

        /** The real format of [name] in [chapter]'s output, read from its header. */
        fun format(
            chapter: DownloadedChapter,
            name: String,
        ): String? = ImageHeaders.detect(fixture.bytes(chapter, name))
    }

    private fun png(seed: Int = 1) = TestImages.png(10, 14, seed)

    private fun resource(name: String): ByteArray =
        Files.readAllBytes(Path.of(checkNotNull(javaClass.classLoader.getResource(name)).toURI()))

    @Test
    fun `Chapter already in the target format - not rewritten, counted as already, no log`() {
        val context = Context()
        val chapter = context.output("webp", (0 until 3).map { Image(it, 0, "webp", TestImages.webpHeader(10, 20 + it)) })
        val before = context.fixture.snapshot(chapter)
        val run = context.convert("WEBP")
        assertEquals(ChapterMaintenanceState.COMPLETED, run.state)
        assertEquals(listOf(0, 1, 0, 0), listOf(run.converted, run.already, run.failed, run.remaining))
        assertEquals(ChapterMaintenanceOutcome.ALREADY, context.outcome("webp"))
        assertEquals(before, context.fixture.snapshot(chapter))
        val engine = context.engine as FakeImageEngine
        assertTrue(engine.renders.isEmpty() && engine.probes.isEmpty(), "the engine is never asked")
        assertTrue(context.log.records.isEmpty(), "Skipped chapter: no log line")
    }

    @Test
    fun `Chapter outside the filter - a PNG chapter converted to JPEG only from WebP is not rewritten and counts as already`() {
        val context = Context()
        val chapter = context.output("outside", (0 until 3).map { Image(it, 0, "png", png(it)) })
        val before = context.fixture.snapshot(chapter)
        val run = context.convert("JPEG", sources = listOf("WEBP"))
        assertEquals(ChapterMaintenanceTask.ImageFormat(ImageEncoding.Jpeg(80), setOf(ImageFormat.WEBP)), run.task)
        assertEquals(ChapterMaintenanceState.COMPLETED, run.state)
        assertEquals(listOf(0, 1, 0, 0), listOf(run.converted, run.already, run.failed, run.remaining))
        assertEquals(ChapterMaintenanceOutcome.ALREADY, context.outcome("outside"))
        assertEquals(before, context.fixture.snapshot(chapter))
        val engine = context.engine as FakeImageEngine
        assertTrue(engine.renders.isEmpty() && engine.probes.isEmpty(), "the engine is never asked")
        assertTrue(context.log.records.isEmpty())
    }

    @Test
    fun `PNG run - the WebP pages of the filter become PNG of the same size, the JPEG page outside it stays`() {
        val context = Context()
        val jpeg = TestImages.jpegHeader(10, 40)
        val chapter =
            context.output(
                "png",
                listOf(
                    Image(0, 0, "webp", TestImages.webpHeader(10, 20)),
                    Image(1, 0, "jpg", jpeg),
                    Image(2, 0, "webp", TestImages.webpHeader(10, 30)),
                ),
            )
        val run = context.convert("png", quality = null, sources = listOf("WEBP", "AVIF"))
        val task = run.task as ChapterMaintenanceTask.ImageFormat
        assertEquals(ImageFormat.PNG, task.format)
        assertNull(task.quality)
        assertEquals(setOf(ImageFormat.WEBP, ImageFormat.AVIF), task.sources)
        assertEquals(listOf(1, 0, 0, 0), listOf(run.converted, run.already, run.failed, run.remaining))
        assertEquals(List(2) { ImageEncoding.Png }, (context.engine as FakeImageEngine).encodings)
        val expected = listOf("000001__000001.png", "000002__000001.jpg", "000003__000001.png")
        assertEquals(expected, context.names(chapter))
        assertEquals(expected, context.manifestNames(chapter))
        assertEquals(10 to 20, ImageHeaders.dimensions(context.fixture.bytes(chapter, "000001__000001.png")))
        assertEquals("png", context.format(chapter, "000003__000001.png"))
        assertArrayEquals(jpeg, context.fixture.bytes(chapter, "000002__000001.jpg"))
        assertTrue(
            context.log
                .of("INFO")
                .single()
                .contains("to PNG"),
            context.log.records.toString(),
        )
    }

    @Test
    fun `Mixed chapter - only the PNG pages become JPEG, the JPEG parts stay as they are`() {
        val context = Context()
        val parts = listOf(TestImages.jpegHeader(10, 30), TestImages.jpegHeader(10, 31))
        val chapter =
            context.output(
                "mixed",
                listOf(Image(0, 0, "png", png(1)), Image(1, 0, "jpg", parts[0]), Image(1, 1, "jpg", parts[1]), Image(2, 0, "png", png(2))),
            )
        val run = context.convert("jpeg")
        assertEquals(1, run.converted)
        assertEquals(2, (context.engine as FakeImageEngine).renders.size)
        val expected = listOf("000001__000001.jpg", "000002__000001.jpg", "000002__000002.jpg", "000003__000001.jpg")
        assertEquals(expected, context.names(chapter))
        assertEquals(expected, context.manifestNames(chapter))
        assertArrayEquals(parts[0], context.fixture.bytes(chapter, "000002__000001.jpg"))
        assertArrayEquals(parts[1], context.fixture.bytes(chapter, "000002__000002.jpg"))
        assertEquals("jpg", context.format(chapter, "000001__000001.jpg"))
        assertEquals(4, context.fixture.served(chapter)?.size, "the reader serves the converted output")
        val recorded = checkNotNull(context.fixture.repository.downloaded("mixed"))
        assertEquals(
            Files.walk(context.fixture.output(chapter)).use {
                it.filter(Files::isRegularFile).mapToLong(Files::size).sum()
            },
            recorded.bytes,
        )
    }

    @Test
    fun `Animated page - the GIF and APNG are kept, the static PNG pages are converted`() {
        val context = Context()
        val gif = resource("images/animated.gif")
        val apng = resource("images/animated.png")
        val chapter =
            context.output(
                "animated",
                listOf(Image(0, 0, "png", png(1)), Image(1, 0, "gif", gif), Image(2, 0, "png", apng), Image(3, 0, "png", png(3))),
            )
        context.convert("JPEG")
        assertEquals(ChapterMaintenanceOutcome.CONVERTED, context.outcome("animated"))
        assertEquals(listOf("000001__000001.jpg", "000002__000001.gif", "000003__000001.png", "000004__000001.jpg"), context.names(chapter))
        assertArrayEquals(gif, context.fixture.bytes(chapter, "000002__000001.gif"))
        assertArrayEquals(apng, context.fixture.bytes(chapter, "000003__000001.png"))
        val engine = context.engine as FakeImageEngine
        // The engine is asked about neither: the GIF's and the APNG's headers already tell they are animated.
        assertEquals(emptyList<String>(), engine.probes.map { it.fileName.toString() })
        assertEquals(2, engine.renders.size)
    }

    @Test
    fun `Misleading file name - the real format decides, not the extension`() {
        val context = Context()
        val jpeg = TestImages.jpegHeader(10, 22)
        val chapter = context.output("named", listOf(Image(0, 0, "jpg", png(4)), Image(1, 0, "png", jpeg)))
        context.convert("JPEG")
        assertEquals(ChapterMaintenanceOutcome.CONVERTED, context.outcome("named"))
        assertEquals(1, (context.engine as FakeImageEngine).renders.size)
        // The PNG called .jpg is now a real JPEG; the JPEG called .png already was one and is kept.
        assertEquals(listOf("000001__000001.jpg", "000002__000001.png"), context.names(chapter))
        assertEquals("jpg", context.format(chapter, "000001__000001.jpg"))
        assertArrayEquals(jpeg, context.fixture.bytes(chapter, "000002__000001.png"))
    }

    @Test
    fun `Conversion of one image fails - the chapter keeps its original, counts as failed and the run goes on`() {
        val engine =
            FakeImageEngine(pages = ::frames) { call, _ -> if (call == 12) throw ImageEngineFailure(ImageEngineFailure.FAILED) }
        val context = Context(engine)
        val failing = context.output("failing", (0 until 15).map { Image(it, 0, "png", png(it)) })
        val next = context.output("next", listOf(Image(0, 0, "png", png(99))))
        val before = context.fixture.snapshot(failing)
        val run = context.convert("WEBP")
        assertEquals(ChapterMaintenanceState.COMPLETED, run.state)
        assertEquals(listOf(1, 0, 1, 0), listOf(run.converted, run.already, run.failed, run.remaining))
        val item = context.store.items(run.id).single { it.downloadId == "failing" }
        assertEquals(ChapterMaintenanceOutcome.FAILED, item.outcome)
        assertEquals(ImageEngineFailure.FAILED, item.code)
        assertEquals(before, context.fixture.snapshot(failing))
        assertTrue(context.fixture.leftovers().isEmpty(), "no partial files")
        assertEquals(listOf("000001__000001.webp"), context.names(next))
        val warnings = context.log.of("WARN")
        assertEquals(1, warnings.size)
        assertEquals(
            "Image conversion (maintenance): download failing (work \"Work\", chapter \"Chapter\") to WEBP failed " +
                "and kept its original output, code ${ImageEngineFailure.FAILED}",
            warnings.single(),
        )
        assertEquals(1, context.log.of("INFO").size)
    }

    @Test
    fun `a chapter deleted before its turn fails as changed and the run goes on`() {
        val context = Context()
        val gone = context.output("gone", listOf(Image(0, 0, "png", png())))
        context.output("kept", listOf(Image(0, 0, "png", png(2))))
        context.administration.startImageFormat("JPEG", 80, emptyList(), null)
        context.fixture.repository.delete(gone.id, gone.relativePath)
        context.service.runActive { false }
        val run = checkNotNull(context.store.current(ChapterMaintenanceKind.IMAGE_FORMAT))
        assertEquals(listOf(1, 0, 1), listOf(run.converted, run.already, run.failed))
        assertEquals(
            ChapterOutputRewrite.CHAPTER_CHANGED,
            context.store
                .items(run.id)
                .single { it.downloadId == "gone" }
                .code,
        )
    }

    @Test
    fun `CBZ chapter - it stays a CBZ in its place, pages converted in order and ComicInfo kept`() {
        val context = Context()
        val chapter = context.fixture.download("cbz", cbz = true, pages = 3)
        val before = context.fixture.names(chapter)
        assertTrue("ComicInfo.xml" in before)
        context.convert("WEBP", 60)
        assertEquals(ChapterMaintenanceOutcome.CONVERTED, context.outcome(chapter.id))
        assertTrue(Files.isRegularFile(context.fixture.output(chapter)))
        val after = context.fixture.names(chapter)
        assertEquals(before.map { it.replace(".png", ".webp") }, after)
        assertEquals("webp", context.format(chapter, after.first { it.endsWith(".webp") }))
        assertEquals(
            chapter.id,
            context.fixture
                .manifest(chapter)["downloadId"]!!
                .jsonPrimitive.content,
        )
        assertEquals(3, context.fixture.served(chapter)?.size)
        assertEquals(
            Files.size(context.fixture.output(chapter)),
            context.fixture.repository
                .downloaded(chapter.id)
                ?.bytes,
        )
    }

    @Test
    fun `Larger result - the conversion is kept and counted as converted`() {
        val fake = FakeImageEngine()
        val padded =
            object : ImageEngine by fake {
                override fun render(
                    source: Path,
                    destination: Path,
                    region: ImageRegion?,
                    encoding: ImageEncoding,
                    cancelled: () -> Boolean,
                ) {
                    fake.render(source, destination, region, encoding, cancelled)
                    Files.write(destination, ByteArray(50_000), APPEND)
                }
            }
        val context = Context(padded)
        val image = png()
        val chapter = context.output("larger", listOf(Image(0, 0, "png", image)))
        val previous = Files.walk(context.fixture.output(chapter)).use { it.filter(Files::isRegularFile).mapToLong(Files::size).sum() }
        val run = context.convert("JPEG")
        assertEquals(1, run.converted)
        val bytes = checkNotNull(context.fixture.repository.downloaded("larger")).bytes
        assertTrue(bytes > previous + 40_000, "$bytes > $previous")
        // The line tells the size of the images before and after.
        val converted = context.fixture.bytes(chapter, "000001__000001.jpg").size
        assertTrue(converted > image.size + 40_000)
        assertTrue(
            context.log
                .of("INFO")
                .single()
                .contains("${image.size} -> $converted bytes"),
            context.log.of("INFO").single(),
        )
    }

    @Test
    fun `Chapter of 30 pages converted - exactly one log line, without paths`() {
        val context = Context()
        val chapter = context.output("thirty", (0 until 30).map { Image(it, 0, "png", png(it)) })
        context.convert("WEBP")
        assertEquals(ChapterMaintenanceOutcome.CONVERTED, context.outcome("thirty"))
        assertEquals(1, context.log.records.size, context.log.records.toString())
        val line = context.log.of("INFO").single()
        assertTrue(line.startsWith("Image conversion (maintenance): download thirty (work \"Work\", chapter \"Chapter\") to WEBP: "), line)
        for (part in listOf("30 images converted, 0 as JPEG, 0 kept", " -> ")) assertTrue(part in line, "$part in $line")
        assertFalse(context.fixture.downloads.toString() in line || "library/" in line || ".processing" in line, line)
        assertEquals(30, context.names(chapter).count { it.endsWith(".webp") })
    }

    @Test
    fun `Tall PNG page - written as JPEG at the run's quality, the others in WebP, the chapter converted`() {
        val context = Context()
        val tall = TestImages.pngHeader(800, 20_000)
        val chapter =
            context.output("tall", listOf(Image(0, 0, "png", png(1)), Image(1, 0, "png", tall), Image(2, 0, "png", png(2))))
        val run = context.convert("WEBP", 90)
        assertEquals(listOf(1, 0, 0), listOf(run.converted, run.already, run.failed))
        assertEquals(ChapterMaintenanceOutcome.CONVERTED, context.outcome("tall"))
        val expected = listOf("000001__000001.webp", "000002__000001.jpg", "000003__000001.webp")
        assertEquals(expected, context.names(chapter))
        assertEquals(expected, context.manifestNames(chapter))
        assertEquals("jpg", context.format(chapter, "000002__000001.jpg"))
        assertEquals(800 to 20_000, ImageHeaders.dimensions(context.fixture.bytes(chapter, "000002__000001.jpg")))
        assertEquals(3, context.fixture.served(chapter)?.size)
        assertTrue(context.log.of("WARN").isEmpty())
        val line = context.log.of("INFO").single()
        assertTrue("to WEBP: 2 images converted, 1 as JPEG, 0 kept" in line, line)
    }

    @Test
    fun `WebP pages and one tall JPEG page - not rewritten, counted as already`() {
        val context = Context()
        val chapter =
            context.output(
                "tall-jpeg",
                listOf(Image(0, 0, "webp", TestImages.webpHeader(10, 20)), Image(1, 0, "jpg", TestImages.jpegHeader(800, 20_000))),
            )
        val before = context.fixture.snapshot(chapter)
        val run = context.convert("WEBP")
        assertEquals(listOf(0, 1, 0), listOf(run.converted, run.already, run.failed))
        assertEquals(ChapterMaintenanceOutcome.ALREADY, context.outcome("tall-jpeg"))
        assertEquals(before, context.fixture.snapshot(chapter))
        assertTrue((context.engine as FakeImageEngine).renders.isEmpty())
        assertTrue(context.log.records.isEmpty())
    }

    @Test
    fun `Page larger than JPEG allows - kept in PNG, the chapter does not fail because of it`() {
        val context = Context()
        val huge = TestImages.pngHeader(800, 70_000)
        val chapter = context.output("huge", listOf(Image(0, 0, "png", png(1)), Image(1, 0, "png", huge)))
        val run = context.convert("WEBP")
        assertEquals(listOf(1, 0, 0), listOf(run.converted, run.already, run.failed))
        assertEquals(listOf("000001__000001.webp", "000002__000001.png"), context.names(chapter))
        assertArrayEquals(huge, context.fixture.bytes(chapter, "000002__000001.png"))
        assertTrue(context.log.of("WARN").isEmpty())
        assertTrue("1 images converted, 0 as JPEG, 1 kept" in context.log.of("INFO").single(), context.log.of("INFO").single())
    }

    @Test
    fun `the conversion waits while download processing is busy`() {
        val busy = AtomicBoolean(true)
        val context = Context(busy = busy::get)
        context.output("waiting", listOf(Image(0, 0, "png", png())))
        context.administration.startImageFormat("JPEG", 80, emptyList(), null)
        val worker = thread { context.service.runActive { false } }
        Thread.sleep(100)
        assertTrue((context.engine as FakeImageEngine).renders.isEmpty(), "nothing converts while processing is busy")
        assertEquals(ChapterMaintenanceState.RUNNING, context.store.current(ChapterMaintenanceKind.IMAGE_FORMAT)?.state)
        busy.set(false)
        worker.join(5_000)
        assertFalse(worker.isAlive)
        assertEquals(ChapterMaintenanceState.COMPLETED, context.store.current(ChapterMaintenanceKind.IMAGE_FORMAT)?.state)
        assertNotNull(context.store.current(ChapterMaintenanceKind.IMAGE_FORMAT)?.finishedAt)
    }

    @Test
    fun `a cancellation during a chapter leaves it pending with its original output and ends the run cancelled`() {
        lateinit var context: Context
        val engine = FakeImageEngine(pages = ::frames) { call, _ -> if (call == 3) context.administration.cancel() }
        context = Context(engine)
        val first = context.output("first", listOf(Image(0, 0, "png", png(1)), Image(1, 0, "png", png(2))))
        val second = context.output("second", listOf(Image(0, 0, "png", png(3)), Image(1, 0, "png", png(4))))
        val third = context.output("third", listOf(Image(0, 0, "png", png(5))))
        val before = context.fixture.snapshot(second)
        val run = context.convert("JPEG")
        assertEquals(ChapterMaintenanceState.CANCELLED, run.state)
        assertEquals(listOf(1, 0, 0, 2), listOf(run.converted, run.already, run.failed, run.remaining))
        assertEquals(listOf("000001__000001.jpg", "000002__000001.jpg"), context.names(first))
        assertEquals(before, context.fixture.snapshot(second))
        assertEquals(listOf("000001__000001.png"), context.names(third))
        assertEquals(
            listOf(ChapterMaintenanceOutcome.CONVERTED, ChapterMaintenanceOutcome.PENDING, ChapterMaintenanceOutcome.PENDING),
            context.store.items(run.id).map { it.outcome },
        )
        assertTrue(context.fixture.leftovers().isEmpty())
        assertTrue(context.log.of("WARN").isEmpty(), "a cancelled chapter is not a failure")
    }

    @Test
    fun `the chapter in progress advances per image, kept or converted, and starts again with the next chapter`() {
        lateinit var context: Context
        val seen = Collections.synchronizedList(mutableListOf<ChapterMaintenanceProgress?>())
        val engine =
            FakeImageEngine(pages = ::frames) { _, _ ->
                seen += context.service.progress()
                // The overview the routes answer shows the same chapter in progress, for the image run only.
                val overview = context.administration.overview()
                assertEquals(context.service.progress(), overview.imageFormat?.progress)
                assertNull(overview.container)
            }
        context = Context(engine)
        // Nothing in progress before any run.
        assertNull(context.service.progress())
        assertEquals(0, context.service.progressChanges())
        context.output(
            "first",
            listOf(Image(0, 0, "png", png(1)), Image(1, 0, "jpg", TestImages.jpegHeader(10, 30)), Image(2, 0, "png", png(2))),
        )
        context.output("second", listOf(Image(0, 0, "png", png(3)), Image(1, 0, "png", png(4))))
        val started = context.administration.startImageFormat("JPEG", 80, emptyList(), null)
        val before = context.administration.revision()
        context.service.runActive { false }
        val run = checkNotNull(context.store.current(ChapterMaintenanceKind.IMAGE_FORMAT))
        assertEquals(ChapterMaintenanceState.COMPLETED, run.state)

        fun progress(
            id: String,
            done: Int,
            total: Int,
        ) = ChapterMaintenanceProgress(started.id, id, "Work", "Chapter", done, total)
        // Each render sees the images handled before it: the kept JPEG counts as handled.
        assertEquals(listOf(progress("first", 0, 3), progress("first", 2, 3), progress("second", 0, 2), progress("second", 1, 2)), seen)
        // No chapter in progress once the run finished, and none for a run that is not being processed.
        assertNull(context.service.progress())
        assertNull(
            context.administration
                .overview()
                .imageFormat
                ?.progress,
        )
        // One change per chapter start, per image and per chapter end: (1 + 3 + 1) + (1 + 2 + 1).
        assertEquals(9, context.service.progressChanges())
        assertEquals(context.store.revision() + 9, context.administration.revision())
        assertTrue(context.administration.revision() > before)
    }

    @Test
    fun `a cancelled chapter leaves no chapter in progress`() {
        lateinit var context: Context
        val seen = Collections.synchronizedList(mutableListOf<ChapterMaintenanceProgress?>())
        val engine =
            FakeImageEngine(pages = ::frames) { call, _ ->
                seen += context.service.progress()
                if (call == 2) context.administration.cancel()
            }
        context = Context(engine)
        context.output("cancelled", (0 until 4).map { Image(it, 0, "png", png(it)) })
        val run = context.convert("WEBP")
        assertEquals(ChapterMaintenanceState.CANCELLED, run.state)
        assertEquals(listOf(0, 1), seen.map { it?.filesDone })
        assertNull(context.service.progress())
        assertNull(
            context.administration
                .overview()
                .imageFormat
                ?.progress,
        )
    }

    @Test
    fun `a failed chapter clears its progress and the next one starts from zero`() {
        lateinit var context: Context
        val seen = Collections.synchronizedList(mutableListOf<ChapterMaintenanceProgress?>())
        val engine =
            FakeImageEngine(pages = ::frames) { call, _ ->
                seen += context.service.progress()
                if (call == 2) throw ImageEngineFailure(ImageEngineFailure.FAILED)
            }
        context = Context(engine)
        context.output("failing", (0 until 3).map { Image(it, 0, "png", png(it)) })
        context.output("next", listOf(Image(0, 0, "png", png(9))))
        val run = context.convert("JPEG")
        assertEquals(listOf(1, 0, 1), listOf(run.converted, run.already, run.failed))
        assertEquals(listOf("failing" to 0, "failing" to 1, "next" to 0), seen.map { checkNotNull(it).downloadId to it.filesDone })
        assertNull(context.service.progress())
    }

    private companion object {
        /** Two frames for a GIF (the only GIF of these tests is the animated fixture), one otherwise. */
        fun frames(file: Path): Int {
            val head = Files.newInputStream(file).use { it.readNBytes(ImageHeaders.HEADER_LIMIT) }
            return if (ImageHeaders.detect(head) == "gif") 2 else 1
        }
    }
}
