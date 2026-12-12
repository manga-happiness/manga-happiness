package app.mangahappiness.application.models

data class ReadingHistoryResult(
    val entries: List<ReadingHistoryEntry>,
    val nextCursor: String?,
)
