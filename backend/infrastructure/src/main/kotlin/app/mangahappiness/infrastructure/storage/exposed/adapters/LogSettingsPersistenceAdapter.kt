package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.LogSettings
import app.mangahappiness.application.stores.LogSettingsStore
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.LogSettingsTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert

internal class LogSettingsPersistenceAdapter(
    private val db: BusinessDatabase,
) : LogSettingsStore {
    override fun logSettings(): LogSettings =
        db.read {
            LogSettingsTable
                .selectAll()
                .where { LogSettingsTable.id eq 1 }
                .singleOrNull()
                ?.let { LogSettings(it[LogSettingsTable.bufferMegabytes]) }
                ?: LogSettings()
        }

    override fun saveLogSettings(settings: LogSettings) =
        db.write {
            LogSettingsTable.upsert {
                it[id] = 1
                it[bufferMegabytes] = settings.bufferMegabytes
            }
            Unit
        }
}
