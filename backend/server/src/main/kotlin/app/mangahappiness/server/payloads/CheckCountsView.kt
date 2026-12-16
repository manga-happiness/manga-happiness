package app.mangahappiness.server.payloads

import kotlinx.serialization.Serializable

/** How many works of a chapter check ended in each outcome. */
@Serializable
data class CheckCountsView(
    val total: Int,
    val checked: Int,
    val withNews: Int,
    val failed: Int,
    val skipped: Int,
    val pending: Int,
)
