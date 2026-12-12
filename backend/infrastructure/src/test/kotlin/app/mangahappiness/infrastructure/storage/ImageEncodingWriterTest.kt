package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.ImageInspection
import app.mangahappiness.application.models.ImageRegion
import app.mangahappiness.application.models.ImageWriteReason
import app.mangahappiness.application.models.ImageWriteResult
import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.application.ports.ImageInspector
import app.mangahappiness.application.services.ImageEncodingWriter
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections

/** The shared routine that writes one image for a target encoding, over the header parsers and an engine double. */
class ImageEncodingWriterTest {
    @TempDir lateinit var directory: Path

    /** A [FakeImageEngine] that also records the encoding of each render. */
    private class RecordingEngine(
        val fake: FakeImageEngine = FakeImageEngine(),
    ) : ImageEngine by fake {
        val encodings: MutableList<ImageEncoding> = Collections.synchronizedList(mutableListOf())

        override fun render(
            source: Path,
            destination: Path,
            region: ImageRegion?,
            encoding: ImageEncoding,
            cancelled: () -> Boolean,
        ) {
            encodings += encoding
            fake.render(source, destination, region, encoding, cancelled)
        }
    }

    private val scratch: Path by lazy { Files.createDirectories(directory.resolve("scratch")) }

    private fun input(bytes: ByteArray): Path = TestImages.write(directory.resolve("input.bin"), bytes)

    private fun write(
        engine: ImageEngine,
        input: Path,
        target: ImageEncoding,
        inspector: ImageInspector = HeaderImageInspector(),
        cancelled: () -> Boolean = { false },
    ): ImageWriteResult = write(engine, input, ImageConversionTarget.allSources(target), inspector, cancelled)

    private fun write(
        engine: ImageEngine,
        input: Path,
        target: ImageConversionTarget,
        inspector: ImageInspector = HeaderImageInspector(),
        cancelled: () -> Boolean = { false },
    ): ImageWriteResult = ImageEncodingWriter(engine, inspector).write(input, scratch, "000001__000001", target, cancelled)

    private fun empty(): Boolean = Files.list(scratch).use { it.count() } == 0L

    @Test
    fun `kept - already in the target format, nothing to convert or animated, without rendering`() {
        val engine = RecordingEngine()
        assertEquals(ImageWriteResult.Kept, write(engine, input(TestImages.jpegHeader(10, 20)), ImageEncoding.Jpeg(80)))
        assertEquals(ImageWriteResult.Kept, write(engine, input(TestImages.png(10, 14)), ImageEncoding.Keep))
        // Neither asks the engine anything.
        assertTrue(engine.fake.probes.isEmpty() && engine.encodings.isEmpty())
        // An animated GIF: the header cannot tell, so the engine is asked once, and nothing is rendered.
        val animated = RecordingEngine(FakeImageEngine(pages = { 2 }))
        assertEquals(ImageWriteResult.Kept, write(animated, input(TestImages.gifHeader(10, 20)), ImageEncoding.Webp(80)))
        assertEquals(1, animated.fake.probes.size)
        assertTrue(animated.encodings.isEmpty())
        assertTrue(empty())
    }

    @Test
    fun `converted - a static PNG is written in the target format, size kept, the source untouched`() {
        val engine = RecordingEngine()
        val bytes = TestImages.png(10, 14)
        val input = input(bytes)
        val result = write(engine, input, ImageEncoding.Webp(80))
        val written = result as ImageWriteResult.Written
        assertEquals(scratch.resolve("000001__000001.webp"), written.file)
        assertEquals(ImageFormat.WEBP, written.format)
        assertEquals(ImageWriteReason.TARGET, written.reason)
        assertEquals(Files.size(written.file), written.bytes)
        assertEquals(listOf<ImageEncoding>(ImageEncoding.Webp(80)), engine.encodings)
        val head = Files.readAllBytes(written.file)
        assertEquals("webp", ImageHeaders.detect(head))
        assertEquals(10 to 14, ImageHeaders.dimensions(head))
        assertArrayEquals(bytes, Files.readAllBytes(input))
        // The header tells a PNG's size and animation: the engine is never probed.
        assertTrue(engine.fake.probes.isEmpty())
    }

    @Test
    fun `PNG - a static WebP is written as a PNG of the same size, without a quality and without a size rule`() {
        val engine = RecordingEngine()
        val written = write(engine, input(TestImages.webpHeader(10, 14)), ImageEncoding.Png) as ImageWriteResult.Written
        assertEquals(scratch.resolve("000001__000001.png"), written.file)
        assertEquals(ImageFormat.PNG, written.format)
        assertEquals(ImageWriteReason.TARGET, written.reason)
        assertEquals(listOf<ImageEncoding>(ImageEncoding.Png), engine.encodings)
        assertEquals("png", ImageHeaders.detect(Files.readAllBytes(written.file)))
        assertEquals(10 to 14, ImageHeaders.dimensions(Files.readAllBytes(written.file)))
        // A page too tall for WebP is still a PNG.
        val tall = RecordingEngine()
        val png = write(tall, input(TestImages.jpegHeader(800, 20_000)), ImageEncoding.Png) as ImageWriteResult.Written
        assertEquals(ImageFormat.PNG, png.format)
        assertEquals(ImageWriteReason.TARGET, png.reason)
        assertEquals(listOf<ImageEncoding>(ImageEncoding.Png), tall.encodings)
        // A PNG for PNG is kept.
        assertEquals(ImageWriteResult.Kept, write(tall, input(TestImages.png(10, 14)), ImageEncoding.Png))
        assertEquals(1, tall.encodings.size)
    }

    @Test
    fun `outside the filter - kept without asking the engine, inside it - written`() {
        val engine = RecordingEngine()
        val onlyWebp = ImageConversionTarget(ImageEncoding.Jpeg(80), setOf(ImageFormat.WEBP))
        assertEquals(ImageWriteResult.Kept, write(engine, input(TestImages.png(10, 14)), onlyWebp))
        // A GIF outside the filter is settled from its format alone: the engine is not probed for its animation.
        assertEquals(ImageWriteResult.Kept, write(engine, input(TestImages.gifHeader(10, 20)), onlyWebp))
        assertTrue(engine.fake.probes.isEmpty() && engine.encodings.isEmpty())
        assertTrue(empty())
        val written = write(engine, input(TestImages.webpHeader(10, 14)), onlyWebp) as ImageWriteResult.Written
        assertEquals(ImageFormat.JPEG, written.format)
        assertEquals(listOf<ImageEncoding>(ImageEncoding.Jpeg(80)), engine.encodings)
    }

    @Test
    fun `JPEG by size - a PNG too tall for WebP is written as JPEG at the target quality`() {
        val engine = RecordingEngine()
        val written = write(engine, input(TestImages.pngHeader(800, 20_000)), ImageEncoding.Webp(90)) as ImageWriteResult.Written
        assertEquals(scratch.resolve("000001__000001.jpg"), written.file)
        assertEquals(ImageFormat.JPEG, written.format)
        assertEquals(ImageWriteReason.JPEG_BY_SIZE, written.reason)
        assertEquals(listOf<ImageEncoding>(ImageEncoding.Jpeg(90)), engine.encodings)
        assertEquals(800 to 20_000, ImageHeaders.dimensions(Files.readAllBytes(written.file)))
    }

    @Test
    fun `too large - a tall JPEG for WebP and a page larger than a JPEG holds are kept`() {
        val engine = RecordingEngine()
        assertEquals(ImageWriteResult.Kept, write(engine, input(TestImages.jpegHeader(800, 20_000)), ImageEncoding.Webp(90)))
        assertEquals(ImageWriteResult.Kept, write(engine, input(TestImages.pngHeader(800, 70_000)), ImageEncoding.Webp(90)))
        assertEquals(ImageWriteResult.Kept, write(engine, input(TestImages.pngHeader(800, 70_000)), ImageEncoding.Jpeg(90)))
        assertTrue(engine.encodings.isEmpty())
        assertTrue(empty())
    }

    @Test
    fun `the size comes from the engine when the header cannot tell it`() {
        val engine = RecordingEngine()
        val header = HeaderImageInspector()
        val input = input(TestImages.pngHeader(800, 20_000))
        val sizeless =
            object : ImageInspector by header {
                override fun inspect(file: Path): ImageInspection? =
                    if (file == input) ImageInspection(ImageFormat.PNG, null, null, false) else header.inspect(file)
            }
        val written = write(engine, input, ImageEncoding.Webp(70), sizeless) as ImageWriteResult.Written
        assertEquals(ImageWriteReason.JPEG_BY_SIZE, written.reason)
        assertEquals(listOf(input), engine.fake.probes)
    }

    @Test
    fun `an engine failure is thrown as it is`() {
        val engine = FakeImageEngine { _, _ -> throw ImageEngineFailure(ImageEngineFailure.FAILED) }
        val failure = assertThrows<ImageEngineFailure> { write(engine, input(TestImages.png(10, 14)), ImageEncoding.Jpeg(80)) }
        assertEquals(ImageEngineFailure.FAILED, failure.code)
        val unsupported = assertThrows<ImageEngineFailure> { write(engine, input("not an image".toByteArray()), ImageEncoding.Jpeg(80)) }
        assertEquals(ImageEngineFailure.UNSUPPORTED_FORMAT, unsupported.code)
    }

    @Test
    fun `an invalid answer - another format or another size - fails the image`() {
        fun answering(image: ByteArray) =
            object : ImageEngine by FakeImageEngine() {
                override fun render(
                    source: Path,
                    destination: Path,
                    region: ImageRegion?,
                    encoding: ImageEncoding,
                    cancelled: () -> Boolean,
                ) {
                    Files.write(destination, image)
                }
            }
        for (answer in listOf(TestImages.png(10, 14), TestImages.jpegHeader(10, 15))) {
            val failure =
                assertThrows<ImageEngineFailure> { write(answering(answer), input(TestImages.png(10, 14)), ImageEncoding.Jpeg(80)) }
            assertEquals(ImageEngineFailure.INVALID_ANSWER, failure.code)
        }
    }

    @Test
    fun `a cancellation stops the engine and is a CANCELLED file failure`() {
        val failure =
            assertThrows<FileFailure> {
                write(FakeImageEngine(), input(TestImages.png(10, 14)), ImageEncoding.Webp(80), cancelled = { true })
            }
        assertEquals("CANCELLED", failure.code)
        assertTrue(empty())
    }
}
