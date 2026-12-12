package app.mangahappiness.infrastructure.runtime.images

import java.io.IOException

/**
 * Typed failure of an image transfer, raised to the consumer. The message is the [code] only,
 * never payload bytes, paths or upstream text.
 */
class ImageBufferException(
    code: String,
) : IOException(sanitize(code)) {
    /** Stable failure code, e.g. [STALLED_CLIENT] or the code the runner ended the operation with. */
    val code: String = sanitize(code)

    companion object {
        /** The consumer left pending bytes unread longer than the configured timeout. */
        const val STALLED_CLIENT = "STALLED_CLIENT"

        /** The runner kept sending after `pause` beyond the in-flight allowance. */
        const val BUFFER_OVERFLOW = "BUFFER_OVERFLOW"

        /** The consumer closed the stream. */
        const val CLOSED = "CLOSED"

        /** Writing to the download staging file failed. */
        const val WRITE_FAILED = "WRITE_FAILED"

        /** A download image exceeded the largest image accepted. */
        const val TOO_LARGE = "IMAGE_TOO_LARGE"

        /** A failure code that is not a plain token. */
        const val OPERATION_FAILED = "OPERATION_FAILED"

        private val TOKEN = Regex("[A-Z][A-Z0-9_]{0,63}")

        private fun sanitize(code: String): String = if (code.matches(TOKEN)) code else OPERATION_FAILED
    }
}
