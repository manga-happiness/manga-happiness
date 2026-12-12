package app.mangahappiness.server.payloads

import app.mangahappiness.server.payloads.CategoryRuleView
import kotlinx.serialization.Serializable

@Serializable
data class AutomaticDownloadsView(
    val downloadNew: Boolean,
    val skipDuplicates: Boolean,
    val rule: CategoryRuleView,
)
