package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.ImageRegion
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** The split logic over a [FakeImageEngine]; `ImageTransformerLibvipsTest` runs it against libvips. */
class ImageTransformerTest {
    @TempDir lateinit var directory: Path
    private val options = OutputOptions(true, true, 4096)

    @Test
    fun `a 1000 by 12000 page becomes three full width JPEG parts in top to bottom order`() {
        val original = TestImages.write(directory.resolve("original.png"), TestImages.png(1000, 12000))
        val bytes = Files.readAllBytes(original)
        val engine = FakeImageEngine()
        val transformed = ImageTransformer(engine).transform(original, directory.resolve("parts"), 0, options) { false }
        assertNull(transformed.warning)
        assertEquals(listOf(original), engine.splitSessions)
        Files.list(directory.resolve("parts")).use { assertEquals(3, it.count()) }
        assertEquals(
            listOf(ImageRegion(0, 0, 1000, 4000), ImageRegion(0, 4000, 1000, 4000), ImageRegion(0, 8000, 1000, 4000)),
            engine.renders,
        )
        assertEquals((1..3).map { "000001__%06d.jpg".format(it) }, transformed.files.map { it.fileName.toString() })
        for (file in transformed.files) {
            val head = Files.readAllBytes(file)
            assertEquals("jpg", ImageHeaders.detect(head))
            assertEquals(1000 to 4000, ImageHeaders.dimensions(head))
        }
        assertArrayEquals(bytes, Files.readAllBytes(original))
    }

    @Test
    fun `an integer ratio below the threshold and disabled splitting keep the original without the engine`() {
        val engine = FakeImageEngine()
        val short = TestImages.write(directory.resolve("short.png"), TestImages.png(1000, 3999))
        val whole = ImageTransformer(engine).transform(short, directory.resolve("short"), 0, options) { false }
        assertNull(whole.warning)
        assertArrayEquals(Files.readAllBytes(short), Files.readAllBytes(whole.files.single()))
        assertEquals(
            "000001__000001.png",
            whole.files
                .single()
                .fileName
                .toString(),
        )

        val tall = TestImages.write(directory.resolve("tall.png"), TestImages.png(1000, 12000))
        // Splitting disabled copies even an image the engine could not read.
        val disabled =
            ImageTransformer(UnavailableImageEngine)
                .transform(tall, directory.resolve("disabled"), 1, options.copy(splitTallImages = false)) { false }
        assertNull(disabled.warning)
        assertArrayEquals(Files.readAllBytes(tall), Files.readAllBytes(disabled.files.single()))
        assertEquals(
            "000002__000001.png",
            disabled.files
                .single()
                .fileName
                .toString(),
        )
        assertTrue(engine.probes.isEmpty() && engine.renders.isEmpty(), "the engine is not started for a page kept whole")
    }

    @Test
    fun `animated images are kept whole, by their page count or by the APNG animation chunk`() {
        val settings = options.copy(splitTargetHeightPx = 20)
        for (name in listOf("animated.gif", "animated.webp")) {
            val source = resource(name)
            val engine = FakeImageEngine(pages = { 2 })
            val result = ImageTransformer(engine).transform(source, directory.resolve(name.replace('.', '-')), 0, settings) { false }
            assertNull(result.warning, name)
            assertArrayEquals(Files.readAllBytes(source), Files.readAllBytes(result.files.single()), name)
            assertTrue(engine.renders.isEmpty(), name)
        }
        // libvips reads an APNG as one page: its acTL chunk marks the animation.
        val apng = resource("animated.png")
        val engine = FakeImageEngine()
        val result = ImageTransformer(engine).transform(apng, directory.resolve("apng"), 0, settings) { false }
        assertNull(result.warning)
        assertArrayEquals(Files.readAllBytes(apng), Files.readAllBytes(result.files.single()))
        assertTrue(engine.renders.isEmpty())
    }

    @Test
    fun `a tall static AVIF and GIF are cut into JPEG parts like the other static formats`() {
        // A tall AVIF: the header fixture with its `ispe` size raised to 1000 x 12000.
        val avif = javaClass.getResourceAsStream("/images/headers/image.avif")!!.use { it.readAllBytes() }
        val ispe = String(avif, Charsets.ISO_8859_1).indexOf("ispe")
        writeInt(avif, ispe + 8, 1000)
        writeInt(avif, ispe + 12, 12000)
        val tall = TestImages.write(directory.resolve("tall.avif"), avif)
        val engine = FakeImageEngine()
        val result = ImageTransformer(engine).transform(tall, directory.resolve("avif"), 0, options) { false }
        assertNull(result.warning)
        assertEquals(3, result.files.size)
        assertTrue(result.files.all { it.fileName.toString().endsWith(".jpg") })
        assertEquals(listOf(0, 4000, 8000), engine.renders.map { it!!.top })

        // A tall static GIF of 10 x 60 pixels, split every 20 pixels.
        val gif =
            ImageTransformer(
                FakeImageEngine(),
            ).transform(resource("tall.gif"), directory.resolve("gif"), 0, options.copy(splitTargetHeightPx = 20)) {
                false
            }
        assertNull(gif.warning)
        assertEquals(List(3) { 10 to 20 }, gif.files.map { ImageHeaders.dimensions(Files.readAllBytes(it)) })
    }

    @Test
    fun `a failure after some parts removes them and keeps the original with a warning`() {
        val original = TestImages.write(directory.resolve("source.png"), TestImages.png(10, 61))
        val engine =
            FakeImageEngine(beforeRender = { call, _ ->
                if (call == 2) throw ImageEngineFailure(ImageEngineFailure.FAILED)
            })
        val parts = directory.resolve("failed")
        val result = ImageTransformer(engine).transform(original, parts, 0, options.copy(splitTargetHeightPx = 20)) { false }
        assertEquals("IMAGE_PROCESSING_FALLBACK", result.warning)
        assertEquals(2, engine.renders.size, "no further part after the failure")
        Files.list(parts).use { assertEquals(listOf("000001__000001.png"), it.map { file -> file.fileName.toString() }.toList()) }
        assertArrayEquals(Files.readAllBytes(original), Files.readAllBytes(result.files.single()))
    }

    @Test
    fun `an unavailable engine, a wrong part or an unknown format keep the original with a warning and nothing is cut here`() {
        val original = TestImages.write(directory.resolve("source.png"), TestImages.png(10, 61))
        val settings = options.copy(splitTargetHeightPx = 20)
        val unavailable =
            ImageTransformer(
                UnavailableImageEngine,
            ).transform(original, directory.resolve("unavailable"), 0, settings) { false }
        assertEquals("IMAGE_PROCESSING_FALLBACK", unavailable.warning)
        assertArrayEquals(Files.readAllBytes(original), Files.readAllBytes(unavailable.files.single()))

        // A part whose header does not match its region is refused.
        val wrong = FakeImageEngine(afterRender = { _, destination -> Files.write(destination, TestImages.jpegHeader(10, 1)) })
        val checked = ImageTransformer(wrong).transform(original, directory.resolve("wrong"), 0, settings) { false }
        assertEquals("IMAGE_PROCESSING_FALLBACK", checked.warning)
        Files.list(directory.resolve("wrong")).use { assertEquals(1, it.count()) }

        val unknown = directory.resolve("unknown.avif").also { Files.writeString(it, "unsupported fixture") }
        val unsupported = ImageTransformer(FakeImageEngine()).transform(unknown, directory.resolve("unsupported"), 0, options) { false }
        assertEquals("UNSUPPORTED_IMAGE_FORMAT", unsupported.warning)
        assertArrayEquals(Files.readAllBytes(unknown), Files.readAllBytes(unsupported.files.single()))
    }

    @Test
    fun `more than ten thousand parts keep the original with the processing limit warning`() {
        // A PNG header announcing 4 x 60 000 pixels split every 5 pixels: 12 000 parts.
        val bytes = TestImages.png(1, 1)
        writeInt(bytes, 16, 4)
        writeInt(bytes, 20, 60_000)
        val original = TestImages.write(directory.resolve("huge.png"), bytes)
        val engine = FakeImageEngine()
        val limited =
            ImageTransformer(
                engine,
            ).transform(original, directory.resolve("limited"), 0, options.copy(splitTargetHeightPx = 5)) { false }
        assertEquals("IMAGE_PROCESSING_LIMIT", limited.warning)
        assertTrue(engine.renders.isEmpty())
        assertArrayEquals(bytes, Files.readAllBytes(limited.files.single()))
    }

    @Test
    fun `cancellation stops the split, leaves the input untouched and publishes no parts`() {
        val original = TestImages.write(directory.resolve("source.png"), TestImages.png(10, 61))
        val before = Files.readAllBytes(original)
        val parts = directory.resolve("cancelled")
        val failure =
            assertThrows(FileFailure::class.java) {
                ImageTransformer(UnavailableImageEngine).transform(original, parts, 0, options.copy(splitTargetHeightPx = 20)) { true }
            }
        assertEquals("CANCELLED", failure.code)
        // Cancelled while the engine renders the second part.
        val engine =
            FakeImageEngine(beforeRender = { call, _ ->
                if (call == 2) throw ImageEngineFailure(ImageEngineFailure.CANCELLED)
            })
        val during =
            assertThrows(FileFailure::class.java) {
                ImageTransformer(engine).transform(original, parts, 0, options.copy(splitTargetHeightPx = 20)) { false }
            }
        assertEquals("CANCELLED", during.code)
        assertArrayEquals(before, Files.readAllBytes(original))
        Files.list(parts).use { assertEquals(0, it.count()) }
    }

    @Test
    fun `without a conversion the parts are JPEG 100, the same calls and names as before the conversion existed`() {
        val original = TestImages.write(directory.resolve("keep.png"), TestImages.png(1000, 12000))
        val engine = FakeImageEngine()
        val result = ImageTransformer(engine).transform(original, directory.resolve("keep"), 0, options) { false }
        assertNull(result.warning)
        assertTrue(result.split && !result.whole)
        assertEquals(List(3) { ImageEncoding.Jpeg(100) }, engine.encodings)
        assertEquals((1..3).map { "000001__%06d.jpg".format(it) }, result.files.map { it.fileName.toString() })
    }

    @Test
    fun `with a WebP conversion the parts are written straight as WebP at its quality`() {
        val original = TestImages.write(directory.resolve("webp.png"), TestImages.png(1000, 12000))
        val engine = FakeImageEngine()
        val result =
            ImageTransformer(
                engine,
            ).transform(original, directory.resolve("webp"), 0, options.copy(imageEncoding = ImageEncoding.Webp(90))) {
                false
            }
        assertNull(result.warning)
        assertEquals(List(3) { ImageEncoding.Webp(90) }, engine.encodings)
        assertEquals((1..3).map { "000001__%06d.webp".format(it) }, result.files.map { it.fileName.toString() })
        for (file in result.files) {
            val head = Files.readAllBytes(file)
            assertEquals("webp", ImageHeaders.detect(head))
            assertEquals(1000 to 4000, ImageHeaders.dimensions(head))
        }
    }

    @Test
    fun `Tall page split into PNG parts - a WebP page with a PNG conversion is cut straight into PNG parts`() {
        val original = TestImages.write(directory.resolve("tall.webp"), TestImages.webpHeader(1000, 12000))
        val engine = FakeImageEngine()
        val result =
            ImageTransformer(engine).transform(original, directory.resolve("png"), 0, options.copy(imageEncoding = ImageEncoding.Png)) {
                false
            }
        assertNull(result.warning)
        assertTrue(result.split)
        assertEquals(List(3) { ImageEncoding.Png }, engine.encodings)
        assertEquals((1..3).map { "000001__%06d.png".format(it) }, result.files.map { it.fileName.toString() })
        for (file in result.files) {
            val head = Files.readAllBytes(file)
            assertEquals("png", ImageHeaders.detect(head))
            assertEquals(1000 to 4000, ImageHeaders.dimensions(head))
        }
    }

    @Test
    fun `Page outside the filter - its parts are JPEG 100, as without a conversion`() {
        val original = TestImages.write(directory.resolve("outside.png"), TestImages.png(800, 12000))
        val engine = FakeImageEngine()
        val settings = options.copy(imageEncoding = ImageEncoding.Webp(90), imageSourceFormats = setOf(ImageFormat.AVIF))
        val result = ImageTransformer(engine).transform(original, directory.resolve("outside"), 0, settings) { false }
        assertNull(result.warning)
        assertTrue(result.split)
        assertEquals(List(3) { ImageEncoding.Jpeg(100) }, engine.encodings)
        assertEquals((1..3).map { "000001__%06d.jpg".format(it) }, result.files.map { it.fileName.toString() })

        // The same page inside the filter is cut into WebP parts.
        val inside = FakeImageEngine()
        ImageTransformer(inside).transform(
            original,
            directory.resolve("inside"),
            0,
            settings.copy(imageSourceFormats = setOf(ImageFormat.PNG, ImageFormat.AVIF)),
        ) { false }
        assertEquals(List(3) { ImageEncoding.Webp(90) }, inside.encodings)
    }

    @Test
    fun `Writing a PNG part fails - every part of the page goes to JPEG 100 with a warning`() {
        val original = TestImages.write(directory.resolve("source.webp"), TestImages.webpHeader(10, 61))
        val engine =
            FakeImageEngine(beforeRender = { call, _ ->
                if (call == 2) throw ImageEngineFailure(ImageEngineFailure.FAILED)
            })
        val parts = directory.resolve("png-fallback")
        val settings = options.copy(splitTargetHeightPx = 20, imageEncoding = ImageEncoding.Png)
        val result = ImageTransformer(engine).transform(original, parts, 0, settings) { false }
        assertEquals(ImageTransformer.JPEG_FALLBACK, result.warning)
        assertTrue(result.split)
        assertEquals(List(2) { ImageEncoding.Png } + List(4) { ImageEncoding.Jpeg(100) }, engine.encodings)
        assertEquals((1..4).map { "000001__%06d.jpg".format(it) }, result.files.map { it.fileName.toString() })
        Files.list(parts).use { listed ->
            assertEquals(result.files.map { it.fileName.toString() }, listed.map { it.fileName.toString() }.sorted().toList())
        }
    }

    @Test
    fun `parts too tall for WebP are JPEG at the target quality without a warning`() {
        val original = TestImages.write(directory.resolve("long.png"), TestImages.pngHeader(800, 60_000))
        val engine = FakeImageEngine()
        val settings = options.copy(splitTargetHeightPx = 20_000, imageEncoding = ImageEncoding.Webp(80))
        val result = ImageTransformer(engine).transform(original, directory.resolve("long"), 0, settings) { false }
        assertNull(result.warning)
        assertTrue(result.split)
        assertEquals(List(3) { ImageEncoding.Jpeg(80) }, engine.encodings)
        assertEquals(List(3) { 800 to 20_000 }, result.files.map { ImageHeaders.dimensions(Files.readAllBytes(it)) })
        assertTrue(result.files.all { it.fileName.toString().endsWith(".jpg") })
    }

    @Test
    fun `a WebP part that fails sends every part of the page to JPEG with a warning`() {
        val original = TestImages.write(directory.resolve("source.png"), TestImages.png(10, 61))
        val engine =
            FakeImageEngine(beforeRender = { call, _ ->
                if (call == 2) throw ImageEngineFailure(ImageEngineFailure.FAILED)
            })
        val parts = directory.resolve("fallback")
        val settings = options.copy(splitTargetHeightPx = 20, imageEncoding = ImageEncoding.Webp(90))
        val result = ImageTransformer(engine).transform(original, parts, 0, settings) { false }
        assertEquals(ImageTransformer.JPEG_FALLBACK, result.warning)
        assertEquals("IMAGE_CONVERSION_JPEG_FALLBACK", result.warning)
        assertTrue(result.split)
        assertEquals(listOf(original), engine.splitSessions)
        assertEquals(listOf(ImageEncoding.Webp(90), ImageEncoding.Webp(90)) + List(4) { ImageEncoding.Jpeg(90) }, engine.encodings)
        assertEquals((1..4).map { "000001__%06d.jpg".format(it) }, result.files.map { it.fileName.toString() })
        // The WebP part written before the failure is gone: only the JPEG parts are left.
        Files.list(parts).use {
            assertEquals(
                result.files.map { it.fileName.toString() },
                it
                    .map { file ->
                        file.fileName.toString()
                    }.sorted()
                    .toList(),
            )
        }
        assertTrue(result.files.all { ImageHeaders.detect(Files.readAllBytes(it)) == "jpg" })
    }

    @Test
    fun `a wrong WebP part header retries JPEG in the same split session`() {
        val original = TestImages.write(directory.resolve("source.png"), TestImages.png(10, 61))
        val engine =
            FakeImageEngine(afterRender = { call, destination ->
                if (call == 2) Files.write(destination, TestImages.webpHeader(10, 1))
            })
        val settings = options.copy(splitTargetHeightPx = 20, imageEncoding = ImageEncoding.Webp(90))
        val result = ImageTransformer(engine).transform(original, directory.resolve("parts"), 0, settings) { false }
        assertEquals(ImageTransformer.JPEG_FALLBACK, result.warning)
        assertEquals(listOf(original), engine.splitSessions)
        assertEquals(4, result.files.size)
        assertTrue(result.files.all { ImageHeaders.detect(Files.readAllBytes(it)) == "jpg" })
    }

    @Test
    fun `when the JPEG parts fail too the original page is kept whole and is not converted afterwards`() {
        val original = TestImages.write(directory.resolve("source.png"), TestImages.png(10, 61))
        val engine =
            FakeImageEngine(beforeRender = { call, destination ->
                if (call == 2 || destination.fileName.toString().endsWith(".jpg")) throw ImageEngineFailure(ImageEngineFailure.FAILED)
            })
        val parts = directory.resolve("failed")
        val settings = options.copy(splitTargetHeightPx = 20, imageEncoding = ImageEncoding.Webp(90))
        val result = ImageTransformer(engine).transform(original, parts, 0, settings) { false }
        assertEquals("IMAGE_PROCESSING_FALLBACK", result.warning)
        assertTrue(!result.whole && !result.split, "a page kept by the fallback is not a candidate for a conversion")
        assertEquals(listOf(ImageEncoding.Webp(90), ImageEncoding.Webp(90), ImageEncoding.Jpeg(90)), engine.encodings)
        Files.list(parts).use { assertEquals(listOf("000001__000001.png"), it.map { file -> file.fileName.toString() }.toList()) }
        assertArrayEquals(Files.readAllBytes(original), Files.readAllBytes(result.files.single()))
    }

    @Test
    fun `a JPEG conversion whose part fails keeps the original without a second JPEG attempt`() {
        val original = TestImages.write(directory.resolve("source.png"), TestImages.png(10, 61))
        val engine =
            FakeImageEngine(beforeRender = { call, _ ->
                if (call == 2) throw ImageEngineFailure(ImageEngineFailure.FAILED)
            })
        val settings = options.copy(splitTargetHeightPx = 20, imageEncoding = ImageEncoding.Jpeg(70))
        val result = ImageTransformer(engine).transform(original, directory.resolve("jpeg"), 0, settings) { false }
        assertEquals("IMAGE_PROCESSING_FALLBACK", result.warning)
        assertEquals(List(2) { ImageEncoding.Jpeg(70) }, engine.encodings)
    }

    @Test
    fun `a cancellation while a WebP part is written interrupts without the JPEG fallback`() {
        val original = TestImages.write(directory.resolve("source.png"), TestImages.png(10, 61))
        val engine =
            FakeImageEngine(beforeRender = { call, _ ->
                if (call == 2) throw ImageEngineFailure(ImageEngineFailure.CANCELLED)
            })
        val parts = directory.resolve("cancelled-webp")
        val settings = options.copy(splitTargetHeightPx = 20, imageEncoding = ImageEncoding.Webp(90))
        val failure = assertThrows(FileFailure::class.java) { ImageTransformer(engine).transform(original, parts, 0, settings) { false } }
        assertEquals("CANCELLED", failure.code)
        assertEquals(2, engine.renders.size, "no JPEG attempt after a cancellation")
        Files.list(parts).use { assertEquals(0, it.count()) }
    }

    private fun resource(name: String): Path =
        directory.resolve(name).also { file -> javaClass.getResourceAsStream("/images/$name")!!.use { Files.copy(it, file) } }

    private fun writeInt(
        bytes: ByteArray,
        offset: Int,
        value: Int,
    ) {
        for (index in 0 until 4) bytes[offset + index] = (value shr (24 - 8 * index)).toByte()
    }
}
