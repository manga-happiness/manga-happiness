package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.ImageInspection
import app.mangahappiness.domain.models.image.ImageFormat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** The header inspection of files and of streams (CBZ entries), which always agree. */
class HeaderImageInspectorTest {
    @TempDir lateinit var directory: Path

    private val inspector = HeaderImageInspector()

    private fun resource(name: String): ByteArray = javaClass.getResourceAsStream("/images/$name")!!.use { it.readBytes() }

    /** Every fixture with the inspection expected of it: format, size and animation. */
    private val fixtures =
        linkedMapOf(
            "headers/baseline.jpg" to ImageInspection(ImageFormat.JPEG, 37, 23, false),
            "headers/progressive.jpg" to ImageInspection(ImageFormat.JPEG, 37, 23, false),
            "headers/image.png" to ImageInspection(ImageFormat.PNG, 37, 23, false),
            "transparent.png" to ImageInspection(ImageFormat.PNG, 8, 24, false),
            "animated.png" to ImageInspection(ImageFormat.PNG, 10, 60, true),
            "headers/image.gif" to ImageInspection(ImageFormat.GIF, 37, 23, false),
            "tall.gif" to ImageInspection(ImageFormat.GIF, 10, 60, false),
            "animated.gif" to ImageInspection(ImageFormat.GIF, 10, 60, true),
            "headers/lossy.webp" to ImageInspection(ImageFormat.WEBP, 37, 23, false),
            "headers/lossless.webp" to ImageInspection(ImageFormat.WEBP, 37, 23, false),
            "headers/extended.webp" to ImageInspection(ImageFormat.WEBP, 37, 23, false),
            "static.webp" to ImageInspection(ImageFormat.WEBP, 10, 60, false),
            "animated.webp" to ImageInspection(ImageFormat.WEBP, 10, 60, true),
            // The engine tells an AVIF's animation.
            "headers/image.avif" to ImageInspection(ImageFormat.AVIF, 37, 23, null),
            "tall.avif" to ImageInspection(ImageFormat.AVIF, 10, 60, null),
        )

    private fun entryName(fixture: String) = fixture.replace('/', '-')

    /** A CBZ holding every fixture, stored or deflated, as the platform's outputs may be. */
    private fun cbz(method: Int): Path {
        val file = directory.resolve("chapter-$method.cbz")
        ZipOutputStream(Files.newOutputStream(file)).use { zip ->
            fixtures.keys.forEach { name ->
                val bytes = resource(name)
                val entry = ZipEntry(entryName(name)).apply { this.method = method }
                if (method == ZipEntry.STORED) {
                    entry.size = bytes.size.toLong()
                    entry.crc =
                        java.util.zip
                            .CRC32()
                            .also { it.update(bytes) }
                            .value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    @Test
    fun `a CBZ entry tells the same format, size and animation as the file, in the five formats`() {
        for (method in listOf(ZipEntry.STORED, ZipEntry.DEFLATED)) {
            ZipFile(cbz(method).toFile()).use { zip ->
                fixtures.forEach { (name, expected) ->
                    val file = TestImages.write(directory.resolve("files").resolve(entryName(name)), resource(name))
                    val fromFile = inspector.inspect(file)
                    val fromEntry = zip.getInputStream(zip.getEntry(entryName(name))).use { inspector.inspect(it) }
                    assertEquals(expected, fromFile, "$name as a file")
                    assertEquals(fromFile, fromEntry, "$name as an entry (method $method)")
                }
            }
        }
        assertEquals(ImageFormat.entries.toSet(), fixtures.values.map { it.format }.toSet())
    }

    @Test
    fun `a stream that is no image is null and is not closed`() {
        val input = Counting("not an image at all".toByteArray().inputStream())
        assertNull(inspector.inspect(input))
        assertTrue(!input.closed)
    }

    @Test
    fun `a still image reads only a bounded prefix of a long stream`() {
        val jpeg = Counting(Endless(TestImages.jpegHeader(800, 1200)))
        assertEquals(ImageInspection(ImageFormat.JPEG, 800, 1200, false), inspector.inspect(jpeg))
        assertEquals(ImageHeaders.HEADER_LIMIT.toLong(), jpeg.count)
        val webp = Counting(Endless(resource("animated.webp")))
        assertEquals(true, inspector.inspect(webp)?.animated)
        assertEquals(ImageHeaders.HEADER_LIMIT.toLong(), webp.count)
    }

    @Test
    fun `a GIF frame beyond the header is walked by its block headers`() {
        // One frame of about a megabyte of data, then the trailer, or a second frame.
        val still = gif(frames = 1, dataBytes = 1_000_000)
        val animated = gif(frames = 2, dataBytes = 1_000_000)
        assertTrue(still.size > ImageHeaders.HEADER_LIMIT)
        assertEquals(false, inspector.inspect(still.inputStream())?.animated)
        assertEquals(true, inspector.inspect(animated.inputStream())?.animated)
        assertEquals(false, inspector.inspect(TestImages.write(directory.resolve("still.gif"), still))?.animated)
        // A GIF without frames, or cut in its first frame, cannot tell.
        assertNull(inspector.inspect(TestImages.gifHeader(10, 20).inputStream())?.animated)
        assertNull(inspector.inspect(still.copyOf(still.size / 2).inputStream())?.animated)
    }

    @Test
    fun `the walk stops at its limit`() {
        val endless = Counting(Endless(gif(frames = 1, dataBytes = 0).copyOf(GIF_FRAME_DATA_START), block = byteArrayOf(1, 0)))
        val inspection = inspector.inspect(endless)
        assertEquals(ImageFormat.GIF, inspection?.format)
        assertNull(inspection?.animated)
        assertTrue(endless.count <= ImageAnimation.WALK_LIMIT + BUFFER, "read ${endless.count} bytes")
    }

    @Test
    fun `a PNG chunk list cut inside a chunk fails as for a file, and one that ends between chunks holds no animation`() {
        // Signature and IHDR (8 + 13 + 4), then a text chunk of 100 bytes cut after 10 of them.
        val png = TestImages.pngHeader(10, 20).copyOf(8 + 25)
        val cut = png + byteArrayOf(0, 0, 0, 100) + "tEXt".toByteArray(Charsets.US_ASCII) + ByteArray(10)
        assertThrows<IOException> { inspector.inspect(cut.inputStream()) }
        assertThrows<IOException> { inspector.inspect(TestImages.write(directory.resolve("cut.png"), cut)) }
        assertEquals(false, inspector.inspect(png.inputStream())?.animated)
        assertEquals(false, inspector.inspect(TestImages.write(directory.resolve("ended.png"), png))?.animated)
    }

    /** A GIF89a of 10 x 20 with [frames] frames of [dataBytes] bytes of image data each, in 255-byte sub-blocks. */
    private fun gif(
        frames: Int,
        dataBytes: Int,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        output.write("GIF89a".toByteArray(Charsets.US_ASCII))
        // Logical screen: 10 x 20, no global colour table.
        output.write(byteArrayOf(10, 0, 20, 0, 0, 0, 0))
        repeat(frames) {
            // A graphic control extension, then the image descriptor, its LZW code size and data.
            output.write(byteArrayOf(0x21, 0xf9.toByte(), 4, 0, 10, 0, 0, 0))
            output.write(byteArrayOf(0x2c, 0, 0, 0, 0, 10, 0, 20, 0, 0, 2))
            var remaining = dataBytes
            while (remaining > 0) {
                val block = minOf(255, remaining)
                output.write(block)
                output.write(ByteArray(block) { 0x55 })
                remaining -= block
            }
            output.write(0)
        }
        output.write(0x3b)
        return output.toByteArray()
    }

    /** Counts the bytes read or skipped, and whether it was closed. */
    private class Counting(
        private val input: InputStream,
    ) : InputStream() {
        var count = 0L
        var closed = false

        override fun read(): Int = input.read().also { if (it >= 0) count++ }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = input.read(b, off, len).also { if (it > 0) count += it }

        override fun skip(n: Long): Long = input.skip(n).also { count += it }

        override fun close() {
            closed = true
        }
    }

    /** [prefix], then [block] repeated without end. */
    private class Endless(
        private val prefix: ByteArray,
        private val block: ByteArray = byteArrayOf(0),
    ) : InputStream() {
        private var position = 0L

        override fun read(): Int {
            val value =
                if (position < prefix.size) {
                    prefix[position.toInt()]
                } else {
                    block[((position - prefix.size) % block.size).toInt()]
                }
            position++
            return value.toInt() and 0xff
        }
    }

    private companion object {
        /** Where the image data starts in [gif]: header, screen, extension, descriptor and LZW code size. */
        const val GIF_FRAME_DATA_START = 6 + 7 + 8 + 11

        /** What the inspector's buffer may read ahead of the walk. */
        const val BUFFER = 64L * 1024
    }
}
