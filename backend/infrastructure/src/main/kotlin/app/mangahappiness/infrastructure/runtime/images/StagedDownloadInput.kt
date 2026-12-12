package app.mangahappiness.infrastructure.runtime.images

import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/**
 * The bytes of a completed download already written to its job staging file. The download files
 * adapter recognises it and promotes [target] in place instead of copying; any other reader gets
 * the file's bytes, opened on first read. Closing releases the target (deleting it unless promoted).
 */
class StagedDownloadInput(
    val target: DownloadStagingTarget,
) : InputStream() {
    private var input: InputStream? = null
    private var closed = false

    private fun input(): InputStream {
        if (closed) throw IOException("Staged download closed")
        return input ?: Files.newInputStream(target.path, NOFOLLOW_LINKS).also { input = it }
    }

    override fun read(): Int = input().read()

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int = input().read(buffer, offset, length)

    override fun close() {
        if (closed) return
        closed = true
        try {
            input?.close()
        } finally {
            target.release()
        }
    }
}
