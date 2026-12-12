package app.mangahappiness.server.payloads

import app.mangahappiness.server.payloads.CategoryRuleView
import kotlinx.serialization.Serializable

@Serializable
data class AutomaticDownloadsBody(
    val downloadNew: Boolean,
    val skipDuplicates: Boolean,
    val rule: CategoryRuleView = CategoryRuleView(),
)
