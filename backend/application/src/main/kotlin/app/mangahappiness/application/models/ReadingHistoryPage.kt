package app.mangahappiness.application.models

data class ReadingHistoryPage(
    val entries: List<HistoryRecord>,
    val nextCursor: String?,
)
