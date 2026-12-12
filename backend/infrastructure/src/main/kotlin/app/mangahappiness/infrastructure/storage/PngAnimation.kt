package app.mangahappiness.infrastructure.storage

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ

/**
 * Whether a PNG is animated (APNG), which libvips reads as one frame: the format places its
 * animation control chunk `acTL` before the first `IDAT`. Only chunk headers are read.
 */
internal object PngAnimation {
    private const val SIGNATURE = 8L

    /** Whether the PNG at [path] declares an animation; a cut chunk list is an [IOException]. */
    fun declared(path: Path): Boolean =
        FileChannel.open(path, READ).use { channel ->
            var offset = SIGNATURE
            val size = channel.size()
            while (offset + 8 <= size) {
                val header = ByteBuffer.allocate(8)
                channel.position(offset)
                while (header.hasRemaining()) if (channel.read(header) < 0) throw IOException("Truncated container")
                val length = Integer.toUnsignedLong(header.getInt(0))
                when (String(header.array(), 4, 4, Charsets.US_ASCII)) {
                    "acTL" -> return true
                    "IDAT", "IEND" -> return false
                }
                offset += 12 + length
                if (offset > size) throw IOException("Truncated container")
            }
            false
        }
}
