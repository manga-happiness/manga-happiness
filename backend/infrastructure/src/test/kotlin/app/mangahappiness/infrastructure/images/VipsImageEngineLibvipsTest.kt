package app.mangahappiness.infrastructure.images

import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.ImageRegion
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.infrastructure.storage.ImageHeaders
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** The engine against the real libvips of [LibvipsTestEnvironment]; skipped without it, unless CI requires it. */
class VipsImageEngineLibvipsTest {
    private lateinit var libvips: LibvipsTestEnvironment
    private lateinit var directory: Path
    private lateinit var engine: VipsImageEngine

    @BeforeEach
    fun setUp() {
        libvips = LibvipsTestEnvironment.open()
        directory = libvips.directory
        engine = VipsImageEngine(libvips.command, directory)
    }

    @AfterEach
    fun tearDown() {
        if (::libvips.isInitialized) libvips.close()
    }

    @Test
    fun `the startup check passes and removes its folder`() {
        engine.verify()
        assertFalse(Files.exists(directory.resolve("staging").resolve(".libvips-check")))
    }

    @Test
    fun `probe reads the real format, the size and the pages`() {
        assertProbe("images/headers/baseline.jpg", ImageFormat.JPEG, 37, 23, 1)
        assertProbe("images/headers/image.png", ImageFormat.PNG, 37, 23, 1)
        assertProbe("images/headers/image.gif", ImageFormat.GIF, 37, 23, 1)
        assertProbe("images/headers/image.avif", ImageFormat.AVIF, 37, 23, 1)
        assertProbe("images/static.webp", ImageFormat.WEBP, 10, 60, 1)
        // Animated images: n-pages above one, the size of one frame.
        assertProbe("images/animated.gif", ImageFormat.GIF, 10, 60, 2, animated = true)
        assertProbe("images/animated.webp", ImageFormat.WEBP, 10, 60, 2, animated = true)
        // The header decides, not the name.
        val misleading = copy("images/headers/image.png", "misleading.jpg")
        assertEquals(ImageFormat.PNG, engine.probe(misleading).format)
    }

    @Test
    fun `crops and conversions keep the dimensions`() {
        val webp = copy("images/static.webp", "static.webp")
        val part = directory.resolve("part.jpg")
        engine.render(webp, part, ImageRegion(0, 20, 10, 40), ImageEncoding.Jpeg(100)) { false }
        assertEquals("jpg" to (10 to 40), header(part))
        // Crop parts keep full chroma, as before the engine existed.
        assertEquals("4:4:4", field(part, "jpeg-chroma-subsample"))

        val png = copy("images/headers/image.png", "image.png")
        val converted = directory.resolve("image.webp")
        engine.render(png, converted, null, ImageEncoding.Webp(80)) { false }
        assertEquals("webp" to (37 to 23), header(converted))

        val avif = copy("images/headers/image.avif", "image.avif")
        val jpeg = directory.resolve("image.jpg")
        engine.render(avif, jpeg, null, ImageEncoding.Jpeg(80)) { false }
        assertEquals("jpg" to (37 to 23), header(jpeg))
    }

    @Test
    fun `a transparent PNG becomes a JPEG on a white background`() {
        val png = copy("images/transparent.png", "transparent.png")
        val jpeg = directory.resolve("transparent.jpg")
        engine.render(png, jpeg, null, ImageEncoding.Jpeg(80)) { false }
        assertEquals("jpg" to (8 to 24), header(jpeg))
        val pixel = libvips.pixel(jpeg, 4, 12)
        assertEquals(3, pixel.size, "three bands, no alpha")
        assertTrue(pixel.all { it >= 250 }, "white background: $pixel")
    }

    @Test
    fun `a transparent WebP becomes a PNG of the same size with its alpha kept`() {
        val webp = copy("images/transparent.webp", "transparent.webp")
        val png = directory.resolve("transparent.png")
        engine.render(webp, png, null, ImageEncoding.Png) { false }
        assertEquals("png" to (8 to 24), header(png))
        assertEquals("4", field(png, "bands"), "the alpha band is kept")
        // Opaque red on top, fully transparent below: nothing flattened on white.
        assertEquals(listOf(255.0, 0.0, 0.0, 255.0), libvips.pixel(png, 4, 4))
        assertEquals(0.0, libvips.pixel(png, 4, 20).last(), "transparent")
    }

    @Test
    fun `a libvips error is a typed failure and leaves no file`() {
        val broken = directory.resolve("broken.png")
        val png = Files.readAllBytes(source("images/headers/image.png"))
        // A valid signature and IHDR, then the image data cut short.
        Files.write(broken, png.copyOf(40))
        val destination = directory.resolve("broken.jpg")
        val failure = assertThrows<ImageEngineFailure> { engine.render(broken, destination, null, ImageEncoding.Jpeg(80)) { false } }
        assertEquals(ImageEngineFailure.FAILED, failure.code)
        assertFalse(Files.exists(destination), "no partial file")
    }

    @Test
    fun `cancellation stops libvips and leaves no partial file`() {
        val large = largePng(directory.resolve("large.png"), 4_000, 50_000)
        val destination = directory.resolve("large.jpg")
        val started = System.nanoTime()
        val failure =
            assertThrows<ImageEngineFailure> {
                engine.render(large, destination, null, ImageEncoding.Jpeg(80)) {
                    // Cancel once libvips is writing the output, or after a while.
                    Files.exists(destination) || System.nanoTime() - started > Duration.ofSeconds(3).toNanos()
                }
            }
        assertEquals(ImageEngineFailure.CANCELLED, failure.code)
        assertFalse(Files.exists(destination), "no partial file")
        assertTrue(System.nanoTime() - started < Duration.ofSeconds(30).toNanos(), "stopped without waiting for libvips")
    }

    private fun assertProbe(
        resource: String,
        format: ImageFormat,
        width: Int,
        height: Int,
        pages: Int,
        animated: Boolean = false,
    ) {
        val probe = engine.probe(copy(resource, resource.substringAfterLast('/')))
        assertEquals(format, probe.format, resource)
        assertEquals(width to height, probe.width to probe.height, resource)
        assertEquals(pages, probe.pages, resource)
        assertEquals(animated, probe.animated, resource)
    }

    private fun source(resource: String): Path = Path.of(javaClass.getResource("/$resource")!!.toURI())

    private fun copy(
        resource: String,
        name: String,
    ): Path = Files.copy(source(resource), directory.resolve(name))

    private fun header(file: Path): Pair<String?, Pair<Int, Int>?> {
        val head = Files.newInputStream(file).use { it.readNBytes(ImageHeaders.HEADER_LIMIT) }
        return ImageHeaders.detect(head) to ImageHeaders.dimensions(head)
    }

    private fun field(
        file: Path,
        name: String,
    ): String = libvips.tool("vipsheader", "-f", name, file.toAbsolutePath().toString()).trim()

    private companion object {
        /** A grey PNG of [width] x [height] pixels, small on disk but slow to decode and encode. */
        fun largePng(
            file: Path,
            width: Int,
            height: Int,
        ): Path {
            Files.newOutputStream(file).use { output ->
                output.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
                chunk(output, "IHDR") {
                    it.writeInt(width)
                    it.writeInt(height)
                    // 8-bit greyscale, deflate, no filter method, no interlace.
                    it.write(byteArrayOf(8, 0, 0, 0, 0))
                }
                val compressed = ByteArrayOutputStream()
                DeflaterOutputStream(compressed, Deflater(Deflater.BEST_SPEED)).use { deflate ->
                    val row = ByteArray(width + 1) { if (it == 0) 0 else 128.toByte() }
                    repeat(height) { deflate.write(row) }
                }
                chunk(output, "IDAT") { it.write(compressed.toByteArray()) }
                chunk(output, "IEND") {}
            }
            return file
        }

        private fun chunk(
            output: OutputStream,
            type: String,
            body: (DataOutputStream) -> Unit,
        ) {
            val data = ByteArrayOutputStream().also { bytes -> DataOutputStream(bytes).use(body) }.toByteArray()
            val typed = type.toByteArray(Charsets.US_ASCII) + data
            val crc = CRC32().also { it.update(typed) }
            DataOutputStream(output).run {
                writeInt(data.size)
                write(typed)
                writeInt(crc.value.toInt())
                flush()
            }
        }
    }
}
