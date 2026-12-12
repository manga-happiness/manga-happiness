package app.mangahappiness.application.models

import java.io.InputStream

/**
 * A cover ready to be served. [sha256] is present only for stored library covers, which are
 * cacheable by content; covers obtained from the source without a stored copy have none.
 */
class CoverContent(
    val contentType: String,
    val length: Long,
    val sha256: String?,
    private val open: () -> InputStream,
) {
    fun open(): InputStream = open.invoke()
}
