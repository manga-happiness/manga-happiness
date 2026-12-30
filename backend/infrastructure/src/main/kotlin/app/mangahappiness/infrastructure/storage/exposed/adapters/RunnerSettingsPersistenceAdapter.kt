package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.domain.models.runner.ChallengeSolver
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.domain.models.runner.RunnerUpdatePolicy
import app.mangahappiness.domain.models.runner.SolverScope
import app.mangahappiness.domain.models.runner.SolverService
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ChallengeSolversTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RunnerSettingsTable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.deleteWhere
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
                    ?: return@read RunnerSettings(solvers = solvers())
            RunnerSettings(
                idleMinutes = row[RunnerSettingsTable.idleMinutes],
                recycleMegabytes = row[RunnerSettingsTable.recycleMegabytes],
                workers = row[RunnerSettingsTable.workers],
                solverIdleMinutes = row[RunnerSettingsTable.solverIdleMinutes],
                solvers = solvers(),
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
            saveSolvers(settings.solvers)
        }

    private fun solvers(): List<ChallengeSolver> =
        ChallengeSolversTable.selectAll().orderBy(ChallengeSolversTable.position to SortOrder.ASC).map {
            ChallengeSolver(
                it[ChallengeSolversTable.stableKey],
                it[ChallengeSolversTable.name],
                it[ChallengeSolversTable.url],
                it[ChallengeSolversTable.enabled],
                it[ChallengeSolversTable.timeoutSeconds],
                SolverService.valueOf(it[ChallengeSolversTable.service]),
                SCOPES.filterValues { column -> it[column] }.keys,
            )
        }

    /** Keeps the row of every solver that stays, whatever its new place in the list. */
    private fun saveSolvers(solvers: List<ChallengeSolver>) {
        ChallengeSolversTable.deleteWhere { ChallengeSolversTable.stableKey notInList solvers.map { it.id } }
        val existing = ChallengeSolversTable.selectAll().map { it[ChallengeSolversTable.stableKey] to it[ChallengeSolversTable.position] }
        // Positions are unique: the ones that stay leave theirs before taking the new ones.
        for ((key, place) in existing) {
            ChallengeSolversTable.update({ ChallengeSolversTable.stableKey eq key }) { it[position] = -place - 1 }
        }
        val kept = existing.map { it.first }.toSet()
        solvers.forEachIndexed { place, solver ->
            if (solver.id in kept) {
                ChallengeSolversTable.update({ ChallengeSolversTable.stableKey eq solver.id }) { it.fill(place, solver) }
            } else {
                ChallengeSolversTable.insert {
                    it[stableKey] = solver.id
                    it.fill(place, solver)
                }
            }
        }
    }

    private fun UpdateBuilder<*>.fill(
        place: Int,
        solver: ChallengeSolver,
    ) {
        this[ChallengeSolversTable.position] = place
        this[ChallengeSolversTable.name] = solver.name
        this[ChallengeSolversTable.url] = solver.url
        this[ChallengeSolversTable.enabled] = solver.enabled
        this[ChallengeSolversTable.timeoutSeconds] = solver.timeoutSeconds
        this[ChallengeSolversTable.service] = solver.service.name
        SCOPES.forEach { (scope, column) -> this[column] = scope in solver.scopes }
    }

    private fun UpdateBuilder<*>.fill(settings: RunnerSettings) {
        this[RunnerSettingsTable.idleMinutes] = settings.idleMinutes
        this[RunnerSettingsTable.recycleMegabytes] = settings.recycleMegabytes
        this[RunnerSettingsTable.workers] = settings.workers
        this[RunnerSettingsTable.solverIdleMinutes] = settings.solverIdleMinutes
        this[RunnerSettingsTable.imageOverflowEnabled] = if (settings.imageOverflowEnabled) 1 else 0
        this[RunnerSettingsTable.imageOverflowQuotaMegabytes] = settings.imageOverflowQuotaMegabytes
        this[RunnerSettingsTable.stalledClientSeconds] = settings.stalledClientSeconds
        this[RunnerSettingsTable.updatePolicy] = settings.updatePolicy.name
        this[RunnerSettingsTable.onlineImagesPerReading] = settings.onlineImagesPerReading
    }

    private companion object {
        val SCOPES =
            mapOf(
                SolverScope.CHALLENGES to ChallengeSolversTable.solvesChallenges,
                SolverScope.PAGES to ChallengeSolversTable.deliversPages,
                SolverScope.SITE_CHECKS to ChallengeSolversTable.passesSiteChecks,
            )
    }
}
