package app.mangahappiness.server.payloads

import kotlinx.serialization.Serializable

@Serializable
data class CheckItemView(
    val libraryId: String,
    val title: String,
    val sourceId: String,
    val outcome: String,
    val reason: String?,
    val discovered: Int,
    val at: Long,
)
