package app.mangahappiness.server.testing

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * Small valid PNG files written byte by byte for server tests, without ImageIO or AWT, and header-only
 * JPEG and WebP files (enough for the header parsers, not for a decoder).
 */
internal object TestImages {
    /** A black 8-bit RGB PNG of [width] x [height] whose top-left pixel is [seed] (0xRRGGBB), to vary the bytes. */
    fun png(
        width: Int,
        height: Int,
        seed: Int = 0,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        output.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
        chunk(output, "IHDR") {
            it.writeInt(width)
            it.writeInt(height)
            // 8-bit truecolour, deflate, adaptive filtering, no interlace.
            it.write(byteArrayOf(8, 2, 0, 0, 0))
        }
        val compressed = ByteArrayOutputStream()
        DeflaterOutputStream(compressed, Deflater(Deflater.BEST_SPEED)).use { deflate ->
            for (y in 0 until height) {
                // Filter type 0, then black pixels.
                val row = ByteArray(width * 3 + 1)
                if (y == 0) {
                    row[1] = (seed shr 16).toByte()
                    row[2] = (seed shr 8).toByte()
                    row[3] = seed.toByte()
                }
                deflate.write(row)
            }
        }
        chunk(output, "IDAT") { it.write(compressed.toByteArray()) }
        chunk(output, "IEND") {}
        return output.toByteArray()
    }

    /** A JPEG that holds only a baseline frame header of [width] x [height]. */
    fun jpegHeader(
        width: Int,
        height: Int,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use {
            it.writeShort(0xffd8)
            it.writeShort(0xffc0)
            it.writeShort(11)
            it.writeByte(8)
            it.writeShort(height)
            it.writeShort(width)
            it.write(byteArrayOf(1, 1, 0x11, 0))
            it.writeShort(0xffd9)
        }
        return output.toByteArray()
    }

    /** A lossless WebP that holds only its `VP8L` header of [width] x [height]. */
    fun webpHeader(
        width: Int,
        height: Int,
    ): ByteArray {
        val bits = ((width - 1) and 0x3fff).toLong() or (((height - 1) and 0x3fff).toLong() shl 14)
        val chunk = byteArrayOf(0x2f) + ByteArray(4) { (bits shr (8 * it)).toByte() } + ByteArray(1)
        val body = "WEBP".toByteArray(Charsets.US_ASCII) + "VP8L".toByteArray(Charsets.US_ASCII) + le32(chunk.size) + chunk
        return "RIFF".toByteArray(Charsets.US_ASCII) + le32(body.size) + body
    }

    private fun le32(value: Int): ByteArray = ByteArray(4) { (value shr (8 * it)).toByte() }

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
