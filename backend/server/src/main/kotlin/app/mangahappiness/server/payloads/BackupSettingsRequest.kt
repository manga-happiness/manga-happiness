package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.backup.BackupSettings
import kotlinx.serialization.Serializable

@Serializable
data class BackupSettingsRequest(
    val groups: List<String>,
    val intervalHours: Int,
    val usePassword: Boolean,
    val enabled: Boolean,
    val retention: Int = BackupSettings.DEFAULT_RETENTION,
)
