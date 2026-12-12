package app.mangahappiness.server.payloads

import app.mangahappiness.server.payloads.CategoryRuleView
import kotlinx.serialization.Serializable

@Serializable
data class ReadaheadView(
    val count: Int,
    val includeOnline: Boolean,
    val skipRead: Boolean,
    val rule: CategoryRuleView,
)
