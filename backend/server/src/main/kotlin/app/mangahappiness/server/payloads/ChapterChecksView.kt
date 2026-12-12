package app.mangahappiness.server.payloads

import app.mangahappiness.server.payloads.CategoryRuleView
import kotlinx.serialization.Serializable

@Serializable
data class ChapterChecksView(
    val intervalHours: Int?,
    val nextScheduledAt: Long?,
    val rule: CategoryRuleView,
    val running: CheckRunView?,
    val latest: CheckRunView?,
)
