package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.stores.ChallengeSolverSettingsStore
import app.mangahappiness.domain.models.source.ChallengeSolverSettings
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ChallengeSolverSettingsTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

internal class ChallengeSolverSettingsPersistenceAdapter(
    private val db: BusinessDatabase,
) : ChallengeSolverSettingsStore {
    override fun challengeSolverSettings(): ChallengeSolverSettings =
        db.read {
            val row = ChallengeSolverSettingsTable.selectAll().where { ChallengeSolverSettingsTable.id eq 1 }.single()
            ChallengeSolverSettings(row[ChallengeSolverSettingsTable.maxConcurrent])
        }

    override fun saveChallengeSolverSettings(settings: ChallengeSolverSettings) =
        db.write {
            val changed =
                ChallengeSolverSettingsTable.update({ ChallengeSolverSettingsTable.id eq 1 }) {
                    it[maxConcurrent] = settings.maxConcurrent
                }
            if (changed == 0) {
                ChallengeSolverSettingsTable.insert {
                    it[id] = 1
                    it[maxConcurrent] = settings.maxConcurrent
                }
            }
        }
}
