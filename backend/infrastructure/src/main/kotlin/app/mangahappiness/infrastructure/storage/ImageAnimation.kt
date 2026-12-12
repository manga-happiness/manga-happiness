package app.mangahappiness.infrastructure.storage

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * Whether an image is animated, from its headers only: never decoding pixels, and walking at most
 * [WALK_LIMIT] bytes of chunk or block headers (skipping their data). Each answer takes the first
 * bytes already read (`head`, at most [ImageHeaders.HEADER_LIMIT]) and, for the walks, the rest of the
 * same image right after them; null means the headers cannot tell within the limit.
 */
internal object ImageAnimation {
    /** The most bytes a walk goes through, head included. */
    const val WALK_LIMIT: Long = 16L * 1024 * 1024

    /**
     * WebP: the simple formats (`VP8 `, `VP8L`) hold one image; the extended one (`VP8X`) is animated
     * when its header sets the animation flag. Null for any other first chunk.
     */
    fun webp(head: ByteArray): Boolean? {
        val bytes = ImageHeaderBytes(head, head.size)
        return when (bytes.ascii(12, 4)) {
            "VP8 ", "VP8L" -> false
            "VP8X" -> bytes.u8(20)?.let { flags -> flags and WEBP_ANIMATION != 0 }
            else -> null
        }
    }

    /**
     * PNG (APNG), which libvips reads as one frame: animated when the animation control chunk `acTL`
     * comes before the first `IDAT`. Only chunk headers are read. A list that ends between two chunks
     * holds no animation; a chunk cut inside is an [IOException], as for a file.
     */
    fun png(
        head: ByteArray,
        rest: InputStream,
    ): Boolean? =
        try {
            pngChunks(Cursor(head, rest))
        } catch (_: BeyondLimit) {
            null
        } catch (_: EOFException) {
            throw IOException("Truncated container")
        }

    /**
     * GIF: animated when a second image descriptor follows the first frame; one frame and then the
     * trailer is a still image. Null for a GIF without frames, a malformed block list, or one whose
     * answer lies beyond the limit or the end of the bytes.
     */
    fun gif(
        head: ByteArray,
        rest: InputStream,
    ): Boolean? =
        try {
            gifBlocks(Cursor(head, rest))
        } catch (_: BeyondLimit) {
            null
        } catch (_: EOFException) {
            null
        }

    private fun pngChunks(cursor: Cursor): Boolean {
        cursor.skip(PNG_SIGNATURE)
        while (true) {
            val header = cursor.readUpTo(PNG_CHUNK_HEADER)
            if (header.size < PNG_CHUNK_HEADER) return false
            val length = ImageHeaderBytes(header, header.size).u32be(0) ?: return false
            when (String(header, 4, 4, Charsets.US_ASCII)) {
                "acTL" -> return true
                "IDAT", "IEND" -> return false
            }
            // The chunk's data and its CRC.
            cursor.skip(length + 4)
        }
    }

    private fun gifBlocks(cursor: Cursor): Boolean? {
        cursor.skip(GIF_SCREEN_PACKED.toLong())
        val packed = cursor.u8()
        // The background colour index and the aspect ratio.
        cursor.skip(2)
        if (packed and COLOR_TABLE != 0) cursor.skip(colorTable(packed))
        var frames = 0
        while (true) {
            when (cursor.u8()) {
                GIF_EXTENSION -> {
                    // The extension label, then its data.
                    cursor.u8()
                    skipSubBlocks(cursor)
                }

                GIF_IMAGE -> {
                    if (++frames > 1) return true
                    cursor.skip(GIF_IMAGE_PACKED.toLong())
                    val image = cursor.u8()
                    if (image and COLOR_TABLE != 0) cursor.skip(colorTable(image))
                    // The LZW minimum code size, then the image data.
                    cursor.u8()
                    skipSubBlocks(cursor)
                }

                GIF_TRAILER -> {
                    return if (frames == 1) false else null
                }

                else -> {
                    return null
                }
            }
        }
    }

    private fun skipSubBlocks(cursor: Cursor) {
        while (true) {
            val length = cursor.u8()
            if (length == 0) return
            cursor.skip(length.toLong())
        }
    }

    /** Bytes of a GIF colour table whose size field is in the low bits of [packed]. */
    private fun colorTable(packed: Int): Long = 3L * (1 shl ((packed and 0x07) + 1))

    /** The walk past [WALK_LIMIT] bytes: the headers cannot tell. */
    private class BeyondLimit : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    /**
     * Reads [head] and then [rest] as one sequence of bytes, counting them against [WALK_LIMIT]; the
     * end of the bytes is an [EOFException] and going beyond the limit is [BeyondLimit].
     */
    private class Cursor(
        private val head: ByteArray,
        private val rest: InputStream,
    ) {
        private var position = 0L

        fun u8(): Int {
            limit(1)
            if (position < head.size) return head[position++.toInt()].toInt() and 0xff
            val value = rest.read()
            if (value < 0) throw EOFException()
            position++
            return value
        }

        /** Up to [count] bytes: fewer only at the end of the bytes. */
        fun readUpTo(count: Int): ByteArray {
            val bytes = ByteArray(count)
            var read = 0
            while (read < count) {
                limit(1)
                if (position < head.size) {
                    bytes[read++] = head[position++.toInt()]
                    continue
                }
                val value = rest.read()
                if (value < 0) break
                bytes[read++] = value.toByte()
                position++
            }
            return bytes.copyOf(read)
        }

        fun skip(count: Long) {
            limit(count)
            var remaining = count
            val inHead = minOf(remaining, maxOf(0L, head.size - position))
            position += inHead
            remaining -= inHead
            while (remaining > 0) {
                val skipped = rest.skip(remaining)
                if (skipped > 0) {
                    position += skipped
                    remaining -= skipped
                } else {
                    // skip may answer 0 before the end: one byte tells whether the bytes ended.
                    if (rest.read() < 0) throw EOFException()
                    position++
                    remaining--
                }
            }
        }

        private fun limit(count: Long) {
            if (count < 0 || position + count > WALK_LIMIT) throw BeyondLimit()
        }
    }

    private const val PNG_SIGNATURE = 8L
    private const val PNG_CHUNK_HEADER = 8

    /** The animation flag of the `VP8X` flags byte. */
    private const val WEBP_ANIMATION = 0x02

    /** The packed byte of the logical screen descriptor, after the signature, width and height. */
    private const val GIF_SCREEN_PACKED = 10

    /** The packed byte of an image descriptor, after its position and size. */
    private const val GIF_IMAGE_PACKED = 8
    private const val COLOR_TABLE = 0x80
    private const val GIF_EXTENSION = 0x21
    private const val GIF_IMAGE = 0x2c
    private const val GIF_TRAILER = 0x3b
}
