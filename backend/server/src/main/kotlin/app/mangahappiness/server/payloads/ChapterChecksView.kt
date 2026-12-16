package app.mangahappiness.server.payloads

import kotlinx.serialization.Serializable

/** The "Atualizações de capítulos" page: the automatic updates, their next times and the current and latest runs. */
@Serializable
data class ChapterChecksView(
    val enabled: Boolean,
    val cron: String,
    val skipUnread: Boolean,
    val skipNotStarted: Boolean,
    val skipCompleted: Boolean,
    val skipCancelled: Boolean,
    val skipHiatus: Boolean,
    val nextFires: List<Long>,
    val rule: CategoryRuleView,
    val running: CheckRunView?,
    val latest: CheckRunView?,
)
