package app.mangahappiness.infrastructure.storage

import java.io.IOException
import java.io.InputStream

/**
 * Width, height and type of an image read from its header only, without decoding pixels: JPEG
 * (frame header), PNG (IHDR), GIF (logical screen descriptor), WebP (`VP8 `, `VP8L` or `VP8X`) and
 * AVIF (`ispe`). At most [HEADER_LIMIT] bytes are read; a header that is cut, malformed, beyond that
 * limit or announces a zero dimension has no dimensions.
 */
internal object ImageHeaders {
    const val HEADER_LIMIT = 256 * 1024
    private const val FIRST_READ = 16 * 1024

    /**
     * Dimensions of the image [input] starts with, reading at most [HEADER_LIMIT] bytes; null when
     * unreadable. Headers almost always sit in the first [FIRST_READ] bytes, so those are read first
     * and the rest only when they hold no header: every parser takes the first header it meets and
     * finds none in a cut one, so the answer is the one a single read of [HEADER_LIMIT] gives.
     */
    fun dimensions(input: InputStream): Pair<Int, Int>? =
        try {
            val head = input.readNBytes(FIRST_READ)
            dimensions(head) ?: if (head.size < FIRST_READ) null else dimensions(head + input.readNBytes(HEADER_LIMIT - head.size))
        } catch (_: IOException) {
            null
        }

    /** Dimensions of the image whose first bytes are [head] (only the first [HEADER_LIMIT] are read). */
    fun dimensions(head: ByteArray): Pair<Int, Int>? {
        val bytes = ImageHeaderBytes(head, minOf(head.size, HEADER_LIMIT))
        // An AVIF whose major brand is another one (such as `mif1`) lists `avif` among its compatible brands.
        val found =
            when (detect(head)) {
                "jpg" -> jpeg(bytes)
                "png" -> png(bytes)
                "gif" -> gif(bytes)
                "webp" -> webp(bytes)
                "avif" -> avif(bytes)
                else -> if (avifBrand(bytes)) avif(bytes) else null
            }
        return found?.takeIf { (width, height) -> width > 0 && height > 0 }
    }

    /**
     * The extension of the image type the first bytes of a file announce (JPEG, PNG, GIF, WebP or
     * AVIF), or null when they announce none, whatever the file is called.
     */
    fun detect(head: ByteArray): String? {
        fun ascii(
            start: Int,
            end: Int,
        ) = if (head.size >= end) String(head, start, end - start, Charsets.US_ASCII) else ""
        return when {
            head.size >= 3 && head[0] == 0xff.toByte() && head[1] == 0xd8.toByte() && head[2] == 0xff.toByte() -> "jpg"
            head.size >= 8 && head.copyOf(8).contentEquals(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10)) -> "png"
            ascii(0, 6) == "GIF87a" || ascii(0, 6) == "GIF89a" -> "gif"
            ascii(0, 4) == "RIFF" && ascii(8, 12) == "WEBP" -> "webp"
            ascii(4, 8) == "ftyp" && ascii(8, 12) in setOf("avif", "avis") -> "avif"
            else -> null
        }
    }

    fun contentType(extension: String): String? =
        when (extension) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "avif" -> "image/avif"
            else -> null
        }

    /**
     * JPEG: walks the marker segments from SOI to the first frame header (SOF0-3, 5-7, 9-11, 13-15),
     * skipping fill bytes, standalone markers (TEM, RSTn) and the length of every other segment. A
     * scan, EOI or a second SOI before the frame header has no dimensions.
     */
    private fun jpeg(bytes: ImageHeaderBytes): Pair<Int, Int>? {
        var position = 2
        while (true) {
            if (bytes.u8(position) != 0xff) return null
            // Any number of 0xFF fill bytes may precede a marker.
            while (bytes.u8(position) == 0xff) position++
            val marker = bytes.u8(position++) ?: return null
            when (marker) {
                TEM, in RST0..RST7 -> continue
                0x00, SOI, EOI, SOS -> return null
            }
            val length = bytes.u16be(position) ?: return null
            if (length < 2) return null
            if (marker in FRAME_HEADERS) {
                if (length < 7) return null
                val height = bytes.u16be(position + 3) ?: return null
                val width = bytes.u16be(position + 5) ?: return null
                return width to height
            }
            position += length
        }
    }

    /** PNG: the IHDR chunk, which must come first, holds the width and height as 32-bit big-endian values. */
    private fun png(bytes: ImageHeaderBytes): Pair<Int, Int>? {
        if (bytes.u32be(8) != 13L || bytes.ascii(12, 4) != "IHDR") return null
        val width = bytes.u32be(16) ?: return null
        val height = bytes.u32be(20) ?: return null
        if (width > Int.MAX_VALUE || height > Int.MAX_VALUE) return null
        return width.toInt() to height.toInt()
    }

    /** GIF: the logical screen descriptor right after the signature, 16-bit little-endian values. */
    private fun gif(bytes: ImageHeaderBytes): Pair<Int, Int>? {
        val width = bytes.u16le(6) ?: return null
        val height = bytes.u16le(8) ?: return null
        return width to height
    }

    /** WebP: the first chunk after the RIFF header is `VP8 ` (lossy), `VP8L` (lossless) or `VP8X` (extended). */
    private fun webp(bytes: ImageHeaderBytes): Pair<Int, Int>? {
        val size = bytes.u32le(16) ?: return null
        val data = 20
        return when (bytes.ascii(12, 4)) {
            // Frame tag (3 bytes, key frame when bit 0 is clear), start code, then 14-bit width and height.
            "VP8 " -> {
                if (size < 10) return null
                val tag = bytes.u8(data) ?: return null
                if (tag and 1 != 0) return null
                if (bytes.u8(data + 3) != 0x9d || bytes.u8(data + 4) != 0x01 || bytes.u8(data + 5) != 0x2a) return null
                val width = bytes.u16le(data + 6) ?: return null
                val height = bytes.u16le(data + 8) ?: return null
                (width and 0x3fff) to (height and 0x3fff)
            }

            // Signature 0x2F, then 14 bits of width - 1, 14 bits of height - 1 and a 3-bit version 0.
            "VP8L" -> {
                if (size < 5 || bytes.u8(data) != 0x2f) return null
                val bits = bytes.u32le(data + 1) ?: return null
                if (bits shr 29 != 0L) return null
                ((bits and 0x3fff) + 1).toInt() to (((bits shr 14) and 0x3fff) + 1).toInt()
            }

            // Flags and reserved bytes, then the canvas width - 1 and height - 1 as 24-bit values.
            "VP8X" -> {
                if (size < 10) return null
                val width = bytes.u24le(data + 4) ?: return null
                val height = bytes.u24le(data + 7) ?: return null
                (width + 1) to (height + 1)
            }

            else -> {
                null
            }
        }
    }

    /** AVIF (ISOBMFF): the first `ispe` property holds the image width and height after its version and flags. */
    private fun avif(bytes: ImageHeaderBytes): Pair<Int, Int>? {
        for (offset in 4..bytes.size - 16) {
            if (bytes.ascii(offset, 4) == "ispe") {
                val width = bytes.u32be(offset + 8) ?: return null
                val height = bytes.u32be(offset + 12) ?: return null
                if (width > Int.MAX_VALUE || height > Int.MAX_VALUE) return null
                return width.toInt() to height.toInt()
            }
        }
        return null
    }

    /** Whether the leading `ftyp` box lists `avif` or `avis` among its compatible brands. */
    private fun avifBrand(bytes: ImageHeaderBytes): Boolean {
        if (bytes.ascii(4, 4) != "ftyp") return false
        val end = minOf(bytes.u32be(0) ?: return false, bytes.size.toLong()).toInt()
        return (16..end - 4 step 4).any { bytes.ascii(it, 4) in setOf("avif", "avis") }
    }

    private const val TEM = 0x01
    private const val RST0 = 0xd0
    private const val RST7 = 0xd7
    private const val SOI = 0xd8
    private const val EOI = 0xd9
    private const val SOS = 0xda

    /** Start-of-frame markers; 0xC4 (DHT), 0xC8 (JPG) and 0xCC (DAC) share the range but are not frames. */
    private val FRAME_HEADERS = (0xc0..0xcf).toSet() - setOf(0xc4, 0xc8, 0xcc)
}
