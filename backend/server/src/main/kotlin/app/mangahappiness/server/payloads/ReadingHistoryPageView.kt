package app.mangahappiness.server.payloads

import kotlinx.serialization.Serializable

@Serializable
data class ReadingHistoryPageView(
    val entries: List<ReadingHistoryEntryView>,
    val nextCursor: String?,
)
