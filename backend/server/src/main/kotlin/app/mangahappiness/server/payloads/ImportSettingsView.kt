package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.imports.ImportSettings
import kotlinx.serialization.Serializable

@Serializable
data class ImportSettingsView(
    val maxFileBytes: Long,
    val maxSessionBytes: Long,
    val maxFiles: Int,
    val maxPendingBytes: Long,
) {
    companion object {
        fun of(settings: ImportSettings) =
            ImportSettingsView(settings.maxFileBytes, settings.maxSessionBytes, settings.maxFiles, settings.maxPendingBytes)
    }
}
