package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.library.ChapterCheckSettings
import kotlinx.serialization.Serializable

/** The automatic updates as the "Atualizações de capítulos" page sends them. */
@Serializable
data class CheckSettingsBody(
    val enabled: Boolean = true,
    val cron: String = ChapterCheckSettings.DEFAULT_CRON,
    val skipUnread: Boolean = true,
    val skipNotStarted: Boolean = true,
    val skipCompleted: Boolean = true,
    val skipCancelled: Boolean = true,
    val skipHiatus: Boolean = true,
) {
    fun settings() = ChapterCheckSettings(enabled, cron, skipUnread, skipNotStarted, skipCompleted, skipCancelled, skipHiatus)
}
