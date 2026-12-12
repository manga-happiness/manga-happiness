package app.mangahappiness.application.models

import java.io.InputStream

data class SourceImage(
    val contentType: String,
    val contentLength: Long?,
    val input: InputStream,
) : AutoCloseable {
    override fun close() = input.close()
}
