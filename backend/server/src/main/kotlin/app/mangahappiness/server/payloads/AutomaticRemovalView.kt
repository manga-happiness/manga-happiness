package app.mangahappiness.server.payloads

import app.mangahappiness.server.payloads.CategoryRuleView
import kotlinx.serialization.Serializable

@Serializable
data class AutomaticRemovalView(
    val afterMarkedRead: Boolean,
    val afterReading: String,
    val offset: Int,
    val users: List<String>,
    val trackerMayRemove: Boolean,
    val removeUnavailable: Boolean,
    val disabledReason: String?,
    val rule: CategoryRuleView,
    /** Every user that can be chosen for the list, disabled ones marked. */
    val candidates: List<RemovalUserView>,
)
