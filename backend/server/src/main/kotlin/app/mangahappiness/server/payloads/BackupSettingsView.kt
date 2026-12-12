package app.mangahappiness.server.payloads

import kotlinx.serialization.Serializable

@Serializable
data class BackupSettingsView(
    val groups: List<String>,
    val intervalHours: Int,
    val usePassword: Boolean,
    val enabled: Boolean,
    val disabledReason: String?,
    /** How many automatic backups are kept; past it, each new one replaces the oldest. */
    val retention: Int,
    val lastRunAt: Long?,
    val nextRunAt: Long?,
)
