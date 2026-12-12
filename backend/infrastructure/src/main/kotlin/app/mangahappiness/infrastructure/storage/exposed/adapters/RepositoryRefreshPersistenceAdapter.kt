package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.stores.RepositoryRefreshStore
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshOrigin
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshRun
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshSettings
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.RepositoryRefreshSettingsTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.statements.UpdateStatement
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

internal class RepositoryRefreshPersistenceAdapter(
    private val db: BusinessDatabase,
) : RepositoryRefreshStore {
    private fun row(): ResultRow = RepositoryRefreshSettingsTable.selectAll().where { RepositoryRefreshSettingsTable.id eq 1 }.single()

    override fun settings(): RepositoryRefreshSettings =
        db.read { RepositoryRefreshSettings(row()[RepositoryRefreshSettingsTable.intervalHours]) }

    override fun saveSettings(value: RepositoryRefreshSettings): RepositoryRefreshSettings {
        write { it[RepositoryRefreshSettingsTable.intervalHours] = value.intervalHours }
        return value
    }

    override fun lastScheduledAt(): Long? = db.read { row()[RepositoryRefreshSettingsTable.lastScheduledAt] }

    override fun markScheduled(at: Long) {
        write { it[RepositoryRefreshSettingsTable.lastScheduledAt] = at }
    }

    override fun latest(): RepositoryRefreshRun? =
        db.read {
            val row = row()
            val origin = row[RepositoryRefreshSettingsTable.lastOrigin] ?: return@read null
            RepositoryRefreshRun(
                RepositoryRefreshOrigin.valueOf(origin),
                checkNotNull(row[RepositoryRefreshSettingsTable.lastStartedAt]),
                row[RepositoryRefreshSettingsTable.lastFinishedAt],
                checkNotNull(row[RepositoryRefreshSettingsTable.lastRefreshed]),
                checkNotNull(row[RepositoryRefreshSettingsTable.lastFailed]),
                checkNotNull(row[RepositoryRefreshSettingsTable.lastUpdatesAvailable]),
            )
        }

    override fun saveLatest(run: RepositoryRefreshRun) {
        write {
            it[RepositoryRefreshSettingsTable.lastOrigin] = run.origin.name
            it[RepositoryRefreshSettingsTable.lastStartedAt] = run.startedAt
            it[RepositoryRefreshSettingsTable.lastFinishedAt] = checkNotNull(run.finishedAt) { "Only a finished run is kept" }
            it[RepositoryRefreshSettingsTable.lastRefreshed] = run.refreshed
            it[RepositoryRefreshSettingsTable.lastFailed] = run.failed
            it[RepositoryRefreshSettingsTable.lastUpdatesAvailable] = run.updatesAvailable
        }
    }

    /** Applies [change] to the single settings row, which must exist. */
    private fun write(change: (UpdateStatement) -> Unit) =
        db.write {
            row()
            RepositoryRefreshSettingsTable.update({ RepositoryRefreshSettingsTable.id eq 1 }) { change(it) }
        }
}
