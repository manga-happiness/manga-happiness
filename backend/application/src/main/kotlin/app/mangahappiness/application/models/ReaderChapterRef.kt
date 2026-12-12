package app.mangahappiness.application.models

/**
 * A chapter by its identity. For neighbours, [origin] says where it would be read from, or
 * [unavailableReason] why it cannot be read.
 */
data class ReaderChapterRef(
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val name: String,
    val number: String? = null,
    val origin: ReaderOrigin? = null,
    val unavailableReason: String? = null,
)
