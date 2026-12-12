package app.mangahappiness.infrastructure.runtime.images

import java.nio.channels.FileChannel
import java.nio.file.Path

/**
 * The partial file in a download job's staging folder that one background image operation streams
 * into, written once by the channel reader ([ImageDirectSink]) and promoted in place by the
 * download files adapter. [release] closes it and deletes whatever was not promoted; it is
 * idempotent.
 */
class DownloadStagingTarget(
    val path: Path,
    val channel: FileChannel,
    /** Largest image accepted; more bytes fail the transfer with `IMAGE_TOO_LARGE`. */
    val maxBytes: Long,
    private val onRelease: () -> Unit,
) {
    private val released =
        java.util.concurrent.atomic
            .AtomicBoolean()

    fun release() {
        if (released.compareAndSet(false, true)) onRelease()
    }
}
