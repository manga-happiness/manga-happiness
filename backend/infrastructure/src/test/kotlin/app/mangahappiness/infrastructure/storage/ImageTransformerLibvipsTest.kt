package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.ImageSplitPart
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.infrastructure.images.LibvipsTestEnvironment
import app.mangahappiness.infrastructure.images.VipsImageEngine
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** The split end to end against the real libvips of [LibvipsTestEnvironment]; skipped without it, unless CI requires it. */
class ImageTransformerLibvipsTest {
    private lateinit var libvips: LibvipsTestEnvironment
    private lateinit var directory: Path
    private lateinit var transformer: ImageTransformer
    private val options = OutputOptions(true, true, 4096)

    @BeforeEach
    fun setUp() {
        libvips = LibvipsTestEnvironment.open()
        directory = libvips.directory
        transformer = ImageTransformer(VipsImageEngine(libvips.command, directory))
    }

    @AfterEach
    fun tearDown() {
        if (::libvips.isInitialized) libvips.close()
    }

    @Test
    fun `a 1000 by 12000 PNG becomes three full width JPEG parts in top to bottom order`() {
        val original = TestImages.write(directory.resolve("original.png"), TestImages.bands(1000, 12000, listOf(RED, GREEN, BLUE)))
        val bytes = Files.readAllBytes(original)
        val result = transformer.transform(original, directory.resolve("parts"), 0, options) { false }
        assertNull(result.warning)
        assertParts(result, 1000, 4000)
        assertArrayEquals(bytes, Files.readAllBytes(original))
    }

    @Test
    fun `a tall static AVIF and GIF are cut into JPEG parts`() {
        for (name in listOf("tall.avif", "tall.gif")) {
            val result =
                transformer.transform(
                    resource(name),
                    directory.resolve(name.replace('.', '-')),
                    0,
                    options.copy(splitTargetHeightPx = 20),
                ) {
                    false
                }
            assertNull(result.warning, name)
            assertParts(result, 10, 20)
        }
    }

    @Test
    fun `animated GIF, WebP and PNG are kept whole`() {
        for (name in listOf("animated.gif", "animated.webp", "animated.png")) {
            val source = resource(name)
            val result =
                transformer.transform(
                    source,
                    directory.resolve(name.replace('.', '-')),
                    0,
                    options.copy(splitTargetHeightPx = 20),
                ) { false }
            assertNull(result.warning, name)
            assertArrayEquals(Files.readAllBytes(source), Files.readAllBytes(result.files.single()), name)
        }
    }

    @Test
    fun `an image libvips cannot cut is kept whole with a warning`() {
        // A valid header announcing 10 x 61 pixels, then the image data cut short.
        val png = TestImages.png(10, 61)
        val broken = TestImages.write(directory.resolve("broken.png"), png.copyOf(png.size - 20))
        val parts = directory.resolve("broken")
        val result = transformer.transform(broken, parts, 0, options.copy(splitTargetHeightPx = 20)) { false }
        assertEquals("IMAGE_PROCESSING_FALLBACK", result.warning)
        assertArrayEquals(Files.readAllBytes(broken), Files.readAllBytes(result.files.single()))
        Files.list(parts).use { assertEquals(1, it.count(), "no part is left") }
    }

    @Test
    fun `large pages use a native intermediate and recover to JPEG after a write fails`() {
        val original = directory.resolve("large.png")
        libvips.tool("vips", "black", original.toString(), "1000", "24000", "--bands=3")
        val stage = Files.createDirectory(directory.resolve("large-parts"))
        val wanted = List(3) { ImageSplitPart(8000, ImageEncoding.Webp(82)) }
        val blocked = Files.createDirectory(stage.resolve(wanted[1].stagingName(1)))
        val engine = VipsImageEngine(libvips.command, directory)
        engine.openSplit(original, stage) { false }.use { session ->
            assertEquals(1, session.write(wanted))
            assertEquals(1000 to 8000, dimensions(stage.resolve(wanted[0].stagingName(0))))
            assertTrue(Files.isRegularFile(stage.resolve("decoded.v")))
            Files.delete(blocked)
            Files.delete(original)
            val jpeg = wanted.map { it.copy(encoding = ImageEncoding.Jpeg(82)) }
            assertNull(session.write(jpeg))
            jpeg.forEachIndexed { index, part -> assertEquals(1000 to 8000, dimensions(stage.resolve(part.stagingName(index)))) }
            session.finish()
        }
    }

    @Test
    fun `split encoders keep transparency in PNG and WebP and use white in JPEG`() {
        val alpha = resource("transparent.webp")
        val original = directory.resolve("alpha-page.png")
        libvips.tool("vips", "replicate", alpha.toString(), original.toString(), "1", "2")
        val engine = VipsImageEngine(libvips.command, directory)
        for (encoding in listOf(ImageEncoding.Png, ImageEncoding.Webp(85), ImageEncoding.Jpeg(85))) {
            val format = checkNotNull(encoding.format)
            val stage = Files.createDirectory(directory.resolve("alpha-${format.extension}"))
            engine.openSplit(original, stage) { false }.use { session ->
                val height = session.probe.height / 2
                val parts = List(2) { ImageSplitPart(height, encoding) }
                assertNull(session.write(parts))
                session.finish()
                val second = stage.resolve(parts[1].stagingName(1))
                assertEquals(format.extension, ImageHeaders.detect(Files.readAllBytes(second)))
                assertEquals(session.probe.width to height, dimensions(second))
                val transparentPixel = libvips.pixel(second, 0, height - 1)
                if (encoding is ImageEncoding.Jpeg) {
                    assertTrue(transparentPixel.size == 3 && transparentPixel.all { it >= 245 }, "$transparentPixel")
                } else {
                    assertTrue(transparentPixel.size == 4 && transparentPixel.last() == 0.0, "$transparentPixel")
                }
            }
        }
    }

    /** Three JPEG parts of [width] x [height], red, green and blue from top to bottom. */
    private fun assertParts(
        result: TransformedPage,
        width: Int,
        height: Int,
    ) {
        assertEquals((1..3).map { "000001__%06d.jpg".format(it) }, result.files.map { it.fileName.toString() })
        for ((index, file) in result.files.withIndex()) {
            val head = Files.readAllBytes(file)
            assertEquals("jpg", ImageHeaders.detect(head))
            assertEquals(width to height, ImageHeaders.dimensions(head))
            val pixel = libvips.pixel(file, width / 2, height / 2)
            assertTrue(
                pixel[index] >= 180 &&
                    pixel
                        .filterIndexed {
                            band,
                            _,
                            ->
                            band != index
                        }.all { it <= 90 },
                "part ${index + 1}: $pixel",
            )
        }
    }

    private fun resource(name: String): Path =
        directory.resolve(name).also { file -> javaClass.getResourceAsStream("/images/$name")!!.use { Files.copy(it, file) } }

    private fun dimensions(file: Path) = Files.newInputStream(file).use(ImageHeaders::dimensions)

    private companion object {
        const val RED = 0xff0000
        const val GREEN = 0x00ff00
        const val BLUE = 0x0000ff
    }
}
