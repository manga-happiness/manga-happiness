package app.mangahappiness.server.payloads

import app.mangahappiness.server.payloads.CategoryRuleView
import kotlinx.serialization.Serializable

@Serializable
data class AutomaticRemovalBody(
    val afterMarkedRead: Boolean,
    val afterReading: String,
    val offset: Int,
    val users: List<String> = emptyList(),
    val trackerMayRemove: Boolean,
    val removeUnavailable: Boolean,
    val rule: CategoryRuleView = CategoryRuleView(),
)
