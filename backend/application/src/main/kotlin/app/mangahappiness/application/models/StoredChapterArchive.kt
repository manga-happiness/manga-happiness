package app.mangahappiness.application.models

import java.io.InputStream

/**
 * The verified CBZ of a downloaded chapter, to send as it is: its [length] in bytes, a [version] that
 * changes with its content, and [open], which opens its bytes from an offset (for a range request).
 */
class StoredChapterArchive(
    val length: Long,
    val version: String,
    val open: (Long) -> InputStream,
)
