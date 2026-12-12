package app.mangahappiness.infrastructure.storage

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/**
 * Small valid images written byte by byte for tests, without ImageIO or AWT: real PNG files (8-bit
 * RGB, decodable by libvips) and JPEG headers that carry only a frame header (enough for the header
 * parsers, not for a decoder).
 */
internal object TestImages {
    /** A black RGB PNG of [width] x [height] whose top-left pixel is [seed] (0xRRGGBB), to vary the bytes. */
    fun png(
        width: Int,
        height: Int,
        seed: Int = 0,
    ): ByteArray = png(width, height) { x, y -> if (x == 0 && y == 0) seed else 0 }

    /** An RGB PNG of [width] x [height] cut into equal horizontal bands of [colors] (0xRRGGBB), top to bottom. */
    fun bands(
        width: Int,
        height: Int,
        colors: List<Int>,
    ): ByteArray = png(width, height) { _, y -> colors[minOf(colors.size - 1, y * colors.size / height)] }

    /** An RGB PNG of [width] x [height] whose pixels [color] gives (0xRRGGBB). */
    fun png(
        width: Int,
        height: Int,
        color: (x: Int, y: Int) -> Int,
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
            val row = ByteArray(width * 3 + 1)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val rgb = color(x, y)
                    row[1 + x * 3] = (rgb shr 16).toByte()
                    row[2 + x * 3] = (rgb shr 8).toByte()
                    row[3 + x * 3] = rgb.toByte()
                }
                deflate.write(row)
            }
        }
        chunk(output, "IDAT") { it.write(compressed.toByteArray()) }
        chunk(output, "IEND") {}
        return output.toByteArray()
    }

    /** A PNG that holds only its `IHDR` of [width] x [height] and `IEND`: header-valid, not decodable, small at any size. */
    fun pngHeader(
        width: Int,
        height: Int,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        output.write(byteArrayOf(137.toByte(), 80, 78, 71, 13, 10, 26, 10))
        chunk(output, "IHDR") {
            it.writeInt(width)
            it.writeInt(height)
            it.write(byteArrayOf(8, 2, 0, 0, 0))
        }
        chunk(output, "IEND") {}
        return output.toByteArray()
    }

    /** A JPEG that holds only a baseline frame header of [width] x [height]: header-valid, not decodable. */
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
            // One component: id 1, no subsampling, quantization table 0.
            it.write(byteArrayOf(1, 1, 0x11, 0))
            it.writeShort(0xffd9)
        }
        return output.toByteArray()
    }

    /** A lossless WebP that holds only its `VP8L` header of [width] x [height]: header-valid, not decodable. */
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

    /** A GIF that holds only a logical screen descriptor of [width] x [height] and the trailer: header-valid, no image. */
    fun gifHeader(
        width: Int,
        height: Int,
    ): ByteArray =
        "GIF89a".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(width.toByte(), (width shr 8).toByte(), height.toByte(), (height shr 8).toByte(), 0, 0, 0, 0x3b)

    fun write(
        path: Path,
        bytes: ByteArray,
    ): Path {
        Files.createDirectories(path.toAbsolutePath().parent)
        return Files.write(path, bytes)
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
