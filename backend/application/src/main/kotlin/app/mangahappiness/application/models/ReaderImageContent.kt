package app.mangahappiness.application.models

import java.io.InputStream

/**
 * Bytes of one reader image. [checksum] (SHA-256) is set for downloaded images, whose bytes never
 * change; [cancel] stops an online transfer when the client leaves. [encodingToken] is the token of
 * the encoding the real-time conversion wrote the bytes in (see [ServedImageEncoding.token]), empty
 * for bytes served as stored.
 */
data class ReaderImageContent(
    val contentType: String,
    val contentLength: Long?,
    val checksum: String?,
    val input: InputStream,
    val encodingToken: String = "",
    val cancel: () -> Unit = {},
) : AutoCloseable {
    override fun close() = input.close()
}
