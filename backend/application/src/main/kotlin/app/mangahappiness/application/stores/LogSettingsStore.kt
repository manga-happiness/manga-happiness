package app.mangahappiness.application.stores

import app.mangahappiness.application.models.LogSettings

/** The size of the in-memory log buffer, one durable row. */
interface LogSettingsStore {
    fun logSettings(): LogSettings

    fun saveLogSettings(settings: LogSettings)
}
