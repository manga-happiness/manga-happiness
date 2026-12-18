package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.stores.ChapterImportSettingsStore
import app.mangahappiness.domain.models.imports.ImportSettings
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterImportSettingsTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert

internal class ChapterImportSettingsPersistenceAdapter(
    private val db: BusinessDatabase,
) : ChapterImportSettingsStore {
    override fun importSettings(): ImportSettings =
        db.read {
            val row = ChapterImportSettingsTable.selectAll().where { ChapterImportSettingsTable.id eq 1 }.single()
            ImportSettings(
                row[ChapterImportSettingsTable.maxFileBytes],
                row[ChapterImportSettingsTable.maxSessionBytes],
                row[ChapterImportSettingsTable.maxFiles],
                row[ChapterImportSettingsTable.maxPendingBytes],
            )
        }

    override fun saveImportSettings(settings: ImportSettings) =
        db.write {
            ChapterImportSettingsTable.upsert {
                it[id] = 1
                it[maxFileBytes] = settings.maxFileBytes
                it[maxSessionBytes] = settings.maxSessionBytes
                it[maxFiles] = settings.maxFiles
                it[maxPendingBytes] = settings.maxPendingBytes
            }
            Unit
        }
}
