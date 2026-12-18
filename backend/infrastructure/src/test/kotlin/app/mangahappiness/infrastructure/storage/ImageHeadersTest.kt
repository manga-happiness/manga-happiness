package app.mangahappiness.infrastructure.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/** The header parsers against the checked-in fixtures of `images/headers` (all 37x23). */
class ImageHeadersTest {
    private fun fixture(name: String): ByteArray = javaClass.getResourceAsStream("/images/headers/$name")!!.use { it.readBytes() }

    private val expected = 37 to 23

    @ParameterizedTest
    @ValueSource(
        strings = [
            "baseline.jpg", "progressive.jpg", "markers.jpg", "image.png", "image.gif", "lossy.webp", "lossless.webp",
            "extended.webp", "image.avif",
        ],
    )
    fun `reads the dimensions of every format and variant from its header`(name: String) {
        assertEquals(expected, ImageHeaders.dimensions(fixture(name)))
        assertEquals(expected, ImageHeaders.dimensions(ByteArrayInputStream(fixture(name))))
    }

    @Test
    fun `reads the existing processing fixtures`() {
        assertEquals(10 to 60, ImageHeaders.dimensions(fixture("../static.webp")))
        assertEquals(10 to 60, ImageHeaders.dimensions(fixture("../animated.webp")))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "baseline.jpg", "progressive.jpg", "markers.jpg", "image.png", "image.gif", "lossy.webp", "lossless.webp",
            "extended.webp", "image.avif",
        ],
    )
    fun `a header cut before the dimensions has none`(name: String) {
        val bytes = fixture(name)
        val cut = headerEnd(name, bytes)
        for (length in 0 until cut) {
            assertNull(ImageHeaders.dimensions(bytes.copyOf(length)), "$name cut at $length")
        }
        assertEquals(expected, ImageHeaders.dimensions(bytes.copyOf(cut)), "$name with its whole header")
    }

    /** The length of [bytes] up to the last byte of the dimensions, found from each format's layout. */
    private fun headerEnd(
        name: String,
        bytes: ByteArray,
    ): Int =
        when (name.substringAfterLast('.')) {
            "jpg" -> frameHeader(bytes) + 9
            "png" -> 24
            "gif" -> 10
            "webp" -> if (name == "lossless.webp") 25 else 30
            else -> String(bytes, Charsets.ISO_8859_1).indexOf("ispe") + 16
        }

    private fun frameHeader(bytes: ByteArray): Int =
        (2 until bytes.size - 1).first { bytes[it] == 0xff.toByte() && (bytes[it + 1].toInt() and 0xff) in setOf(0xc0, 0xc2) }

    @Test
    fun `zero dimensions are no dimensions`() {
        val png =
            fixture("image.png").copyOf().also {
                it[16] = 0
                it[17] = 0
                it[18] = 0
                it[19] = 0
            }
        assertNull(ImageHeaders.dimensions(png))
        val gif =
            fixture("image.gif").copyOf().also {
                it[8] = 0
                it[9] = 0
            }
        assertNull(ImageHeaders.dimensions(gif))
        val jpeg = fixture("baseline.jpg").copyOf()
        val frame = frameHeader(jpeg)
        jpeg[frame + 5] = 0
        jpeg[frame + 6] = 0
        assertNull(ImageHeaders.dimensions(jpeg))
        val lossy =
            fixture("lossy.webp").copyOf().also {
                it[26] = 0
                it[27] = 0
            }
        assertNull(ImageHeaders.dimensions(lossy))
        val avif = fixture("image.avif").copyOf()
        val ispe = String(avif, Charsets.ISO_8859_1).indexOf("ispe")
        for (index in ispe + 8 until ispe + 12) avif[index] = 0
        assertNull(ImageHeaders.dimensions(avif))
    }

    @Test
    fun `JPEG segments that share the frame marker range are skipped, not read as frames`() {
        // SOI, a DHT (0xC4), a DAC (0xCC) and a JPG (0xC8) segment with dimension-like bytes, then SOF0 of 5x3.
        val jpeg =
            bytes(
                0xff,
                0xd8,
                0xff,
                0xc4,
                0x00,
                0x07,
                0x08,
                0x00,
                0x09,
                0x00,
                0x09,
                0xff,
                0xcc,
                0x00,
                0x04,
                0x01,
                0x01,
                0xff,
                0xc8,
                0x00,
                0x07,
                0x08,
                0x00,
                0x09,
                0x00,
                0x09,
                0xff,
                0xd0,
                0xff,
                0xc0,
                0x00,
                0x0b,
                0x08,
                0x00,
                0x03,
                0x00,
                0x05,
                0x01,
                0x01,
                0x11,
                0x00,
            )
        assertEquals(5 to 3, ImageHeaders.dimensions(jpeg))
    }

    @Test
    fun `a JPEG scan or end of image before the frame header has no dimensions`() {
        assertNull(ImageHeaders.dimensions(bytes(0xff, 0xd8, 0xff, 0xda, 0x00, 0x02, 0xff, 0xc0, 0x00, 0x0b, 0x08, 0x00, 0x03, 0x00, 0x05)))
        assertNull(ImageHeaders.dimensions(bytes(0xff, 0xd8, 0xff, 0xd9, 0xff, 0xc0, 0x00, 0x0b, 0x08, 0x00, 0x03, 0x00, 0x05)))
        // A segment that does not start with a marker, and a length shorter than itself.
        assertNull(ImageHeaders.dimensions(bytes(0xff, 0xd8, 0xff, 0xe0, 0x00, 0x04, 0x00, 0x00, 0x12, 0xc0, 0x00, 0x0b)))
        assertNull(ImageHeaders.dimensions(bytes(0xff, 0xd8, 0xff, 0xe0, 0x00, 0x01, 0xff, 0xc0, 0x00, 0x0b, 0x08, 0x00, 0x03, 0x00, 0x05)))
    }

    @Test
    fun `a frame header beyond the read limit has no dimensions`() {
        // An application segment of almost 64 KiB repeated until the frame header lies past the limit.
        val padding = ByteArray(0xfffd)
        val segments = (0 until 5).flatMap { listOf(0xff.toByte(), 0xe1.toByte(), 0xff.toByte(), 0xff.toByte()) + padding.toList() }
        val frame = bytes(0xff, 0xc0, 0x00, 0x0b, 0x08, 0x00, 0x03, 0x00, 0x05, 0x01, 0x01, 0x11, 0x00).toList()
        val jpeg = (bytes(0xff, 0xd8).toList() + segments + frame).toByteArray()
        assertEquals(true, jpeg.size > ImageHeaders.HEADER_LIMIT)
        assertNull(ImageHeaders.dimensions(jpeg))
        // Two segments keep it inside the limit.
        val near = (bytes(0xff, 0xd8).toList() + segments.take(2 * (0xfffd + 4)) + frame).toByteArray()
        assertEquals(5 to 3, ImageHeaders.dimensions(near))
    }

    @Test
    fun `the stream is read only up to the limit`() {
        var read = 0L
        val endless =
            object : InputStream() {
                override fun read(): Int = 0.also { read++ }

                override fun read(
                    buffer: ByteArray,
                    offset: Int,
                    length: Int,
                ): Int {
                    buffer.fill(0, offset, offset + length)
                    read += length
                    return length
                }
            }
        assertNull(ImageHeaders.dimensions(endless))
        assertEquals(ImageHeaders.HEADER_LIMIT.toLong(), read)
    }

    @Test
    fun `a stream is read past its first bytes only when they hold no header`() {
        fun counted(bytes: ByteArray): Pair<Pair<Int, Int>?, Int> {
            val input = ByteArrayInputStream(bytes)
            val found = ImageHeaders.dimensions(input)
            return found to bytes.size - input.available()
        }
        // A page whose header comes first is read no further than its first 16 KiB.
        val png = TestImages.png(30, 40) + ByteArray(200_000)
        assertEquals((30 to 40) to 16 * 1024, counted(png))
        // A frame header behind a large application segment is still found, reading up to the limit.
        val padding = ByteArray(0xfffd)
        val frame = bytes(0xff, 0xc0, 0x00, 0x0b, 0x08, 0x00, 0x03, 0x00, 0x05, 0x01, 0x01, 0x11, 0x00).toList()
        val jpeg =
            (
                bytes(
                    0xff,
                    0xd8,
                    0xff,
                    0xe1,
                    0xff,
                    0xff,
                ).toList() + padding.toList() + frame + ByteArray(300_000).toList()
            ).toByteArray()
        assertEquals((5 to 3) to ImageHeaders.HEADER_LIMIT, counted(jpeg))
    }

    @Test
    fun `an unreadable stream or unknown bytes have no dimensions`() {
        val failing =
            object : InputStream() {
                override fun read(): Int = throw IOException("broken")
            }
        assertNull(ImageHeaders.dimensions(failing))
        assertNull(ImageHeaders.dimensions("not an image at all".toByteArray()))
        assertNull(ImageHeaders.dimensions(ByteArray(0)))
    }

    @Test
    fun `WebP key frames, signatures and versions are checked`() {
        val interframe = fixture("lossy.webp").copyOf().also { it[20] = (it[20].toInt() or 1).toByte() }
        assertNull(ImageHeaders.dimensions(interframe))
        val startCode = fixture("lossy.webp").copyOf().also { it[23] = 0 }
        assertNull(ImageHeaders.dimensions(startCode))
        val signature = fixture("lossless.webp").copyOf().also { it[20] = 0 }
        assertNull(ImageHeaders.dimensions(signature))
        val version = fixture("lossless.webp").copyOf().also { it[24] = (it[24].toInt() or 0x20).toByte() }
        assertNull(ImageHeaders.dimensions(version))
        val unknown = fixture("lossy.webp").copyOf().also { it[15] = 'Y'.code.toByte() }
        assertNull(ImageHeaders.dimensions(unknown))
    }

    @Test
    fun `an AVIF with another major brand is read when its compatible brands list avif`() {
        val mif1 = fixture("image.avif").copyOf().also { "mif1".toByteArray().copyInto(it, 8) }
        assertEquals(expected, ImageHeaders.dimensions(mif1))
        val heic = mif1.copyOf().also { "heic".toByteArray().copyInto(it, 16) }
        assertNull(ImageHeaders.dimensions(heic))
    }

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }
}
