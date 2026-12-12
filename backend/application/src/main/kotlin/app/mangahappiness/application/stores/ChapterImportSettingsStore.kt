package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.imports.ImportSettings

/** The upload limits of the chapter import, one durable row. */
interface ChapterImportSettingsStore {
    fun importSettings(): ImportSettings

    fun saveImportSettings(settings: ImportSettings)
}
