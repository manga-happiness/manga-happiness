package app.mangahappiness.application.models

/**
 * Metadata of the locally stored thumbnail of a library chapter; its file is addressed by [sha256], so
 * chapters with the same image share one file. [sourceThumbnailUrl] is the address it was obtained from.
 */
data class StoredChapterThumbnail(
    val libraryId: String,
    val chapterId: String,
    val sha256: String,
    val contentType: String,
    val bytes: Long,
    val sourceThumbnailUrl: String,
    val storedAt: Long,
)
