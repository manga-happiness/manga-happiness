package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.domain.models.runner.RunnerUpdatePolicy
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.RunnerSettingsTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

internal class RunnerSettingsPersistenceAdapter(
    private val db: BusinessDatabase,
) : RunnerSettingsStore {
    override fun runnerSettings(): RunnerSettings =
        db.read {
            val row =
                RunnerSettingsTable.selectAll().where { RunnerSettingsTable.id eq 1 }.singleOrNull()
                    ?: return@read RunnerSettings()
            RunnerSettings(
                idleMinutes = row[RunnerSettingsTable.idleMinutes],
                recycleMegabytes = row[RunnerSettingsTable.recycleMegabytes],
                workers = row[RunnerSettingsTable.workers],
                solverIdleMinutes = row[RunnerSettingsTable.solverIdleMinutes],
                flareSolverrUrl = row[RunnerSettingsTable.flareSolverrUrl],
                flareSolverrTimeoutSeconds = row[RunnerSettingsTable.flareSolverrTimeoutSeconds],
                imageOverflowEnabled = row[RunnerSettingsTable.imageOverflowEnabled] == 1,
                imageOverflowQuotaMegabytes = row[RunnerSettingsTable.imageOverflowQuotaMegabytes],
                stalledClientSeconds = row[RunnerSettingsTable.stalledClientSeconds],
                updatePolicy = RunnerUpdatePolicy.valueOf(row[RunnerSettingsTable.updatePolicy]),
                onlineImagesPerReading = row[RunnerSettingsTable.onlineImagesPerReading],
            )
        }

    override fun saveRunnerSettings(settings: RunnerSettings) =
        db.write {
            val changed = RunnerSettingsTable.update({ RunnerSettingsTable.id eq 1 }) { it.fill(settings) }
            if (changed == 0) {
                RunnerSettingsTable.insert {
                    it[id] = 1
                    it.fill(settings)
                }
            }
        }

    private fun UpdateBuilder<*>.fill(settings: RunnerSettings) {
        this[RunnerSettingsTable.idleMinutes] = settings.idleMinutes
        this[RunnerSettingsTable.recycleMegabytes] = settings.recycleMegabytes
        this[RunnerSettingsTable.workers] = settings.workers
        this[RunnerSettingsTable.solverIdleMinutes] = settings.solverIdleMinutes
        this[RunnerSettingsTable.flareSolverrUrl] = settings.flareSolverrUrl
        this[RunnerSettingsTable.flareSolverrTimeoutSeconds] = settings.flareSolverrTimeoutSeconds
        this[RunnerSettingsTable.imageOverflowEnabled] = if (settings.imageOverflowEnabled) 1 else 0
        this[RunnerSettingsTable.imageOverflowQuotaMegabytes] = settings.imageOverflowQuotaMegabytes
        this[RunnerSettingsTable.stalledClientSeconds] = settings.stalledClientSeconds
        this[RunnerSettingsTable.updatePolicy] = settings.updatePolicy.name
        this[RunnerSettingsTable.onlineImagesPerReading] = settings.onlineImagesPerReading
    }
}
