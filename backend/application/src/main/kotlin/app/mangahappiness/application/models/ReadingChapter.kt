package app.mangahappiness.application.models

/**
 * A downloaded chapter of a library work with verified files. [id] is opaque and derived from the
 * library entry and the chapter's full original identity, so it survives renames and new downloads.
 * [downloadedAt] is when the selected output was completed.
 */
class ReadingChapter(
    val id: String,
    val name: String,
    val number: String?,
    val uploadedAt: String?,
    val downloadedAt: Long,
    val pageCount: Int,
)
