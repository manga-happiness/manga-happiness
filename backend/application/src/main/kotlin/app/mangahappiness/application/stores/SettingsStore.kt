package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.download.DownloadSettings

interface SettingsStore {
    fun settings(): DownloadSettings

    fun saveSettings(settings: DownloadSettings)

    fun preferences(sourceId: String): Map<String, Any?>

    fun savePreferences(
        sourceId: String,
        values: Map<String, Any?>,
    )
}
