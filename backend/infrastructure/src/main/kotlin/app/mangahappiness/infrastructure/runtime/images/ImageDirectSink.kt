package app.mangahappiness.infrastructure.runtime.images

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.CompletableFuture

/**
 * Download mode: writes each chunk straight to the caller's staging [channel] on the channel
 * reader thread, without a memory window, overflow file or `pause`. Local staging writes are
 * fast enough for the reader thread; a slow disk slows the whole runner pipe, which is accepted
 * for downloads. The caller owns [channel] (opening, forcing, closing and deleting partial files).
 *
 * [result] completes with the number of bytes written on `stream-end`, or exceptionally with an
 * [ImageBufferException] carrying the runner's code or [ImageBufferException.WRITE_FAILED]. On a
 * write failure [onWriteFailure] is called once (outside any lock, must not block) so the owner
 * cancels the runner operation; later chunks are ignored.
 */
class ImageDirectSink(
    private val channel: FileChannel,
    /** Bytes beyond this fail the transfer with [ImageBufferException.TOO_LARGE] (and cancel it). */
    private val maxBytes: Long = Long.MAX_VALUE,
    private val onWriteFailure: () -> Unit,
) : ImageOperationSink {
    private val lock = Any()
    private var written = 0L
    private var ended = false

    /** Completes when the transfer ends. */
    val result: CompletableFuture<Long> = CompletableFuture()

    override fun append(bytes: ByteArray) {
        var code = ImageBufferException.WRITE_FAILED
        val failed =
            synchronized(lock) {
                if (ended) return
                if (written + bytes.size > maxBytes) {
                    ended = true
                    code = ImageBufferException.TOO_LARGE
                    return@synchronized true
                }
                try {
                    val buffer = ByteBuffer.wrap(bytes)
                    while (buffer.hasRemaining()) channel.write(buffer)
                    written += bytes.size
                    false
                } catch (_: IOException) {
                    ended = true
                    true
                }
            }
        if (failed) {
            result.completeExceptionally(ImageBufferException(code))
            onWriteFailure()
        }
    }

    override fun finish() {
        val total =
            synchronized(lock) {
                if (ended) return
                ended = true
                written
            }
        result.complete(total)
    }

    override fun fail(code: String) {
        synchronized(lock) {
            if (ended) return
            ended = true
        }
        result.completeExceptionally(ImageBufferException(code))
    }
}
