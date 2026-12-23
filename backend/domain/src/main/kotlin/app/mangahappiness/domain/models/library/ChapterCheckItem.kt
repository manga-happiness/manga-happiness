package app.mangahappiness.domain.models.library

/**
 * One work of a chapter check: its outcome, the typed reason of a skip or failure (with [httpStatus]
 * when the source answered with an HTTP error) and its news.
 */
data class ChapterCheckItem(
    val libraryId: String,
    val title: String,
    val sourceId: String,
    val outcome: CheckOutcome,
    val reason: String? = null,
    val discovered: Int = 0,
    val at: Long,
    val httpStatus: Int? = null,
)
