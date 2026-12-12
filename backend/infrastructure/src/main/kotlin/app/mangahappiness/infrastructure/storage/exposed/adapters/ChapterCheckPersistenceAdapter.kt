package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.domain.models.library.ChapterCheckItem
import app.mangahappiness.domain.models.library.ChapterCheckRun
import app.mangahappiness.domain.models.library.ChapterCheckSettings
import app.mangahappiness.domain.models.library.CheckIntervalMode
import app.mangahappiness.domain.models.library.CheckOutcome
import app.mangahappiness.domain.models.library.CheckRunState
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterCheckItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterCheckRunsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterCheckSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

internal class ChapterCheckPersistenceAdapter(
    private val db: BusinessDatabase,
) : ChapterCheckStore {
    override fun settings(): ChapterCheckSettings = db.read { ChapterCheckSettings(settingsRow()[ChapterCheckSettingsTable.intervalHours]) }

    override fun saveSettings(value: ChapterCheckSettings): ChapterCheckSettings =
        db.write {
            settingsRow()
            ChapterCheckSettingsTable.update({ ChapterCheckSettingsTable.id eq 1 }) { it[intervalHours] = value.intervalHours }
            value
        }

    override fun lastScheduledAt(): Long? = db.read { settingsRow()[ChapterCheckSettingsTable.lastScheduledAt] }

    override fun start(
        id: String,
        origin: DiscoveryOrigin,
        libraryId: String?,
        at: Long,
    ): ChapterCheckRun? =
        db.write {
            if (runningRows().isNotEmpty()) return@write null
            ChapterCheckRunsTable.insert {
                it[runId] = id
                it[ChapterCheckRunsTable.origin] = origin.name
                it[ChapterCheckRunsTable.libraryId] = libraryId
                it[state] = CheckRunState.RUNNING.name
                it[startedAt] = at
                it[finishedAt] = null
            }
            if (origin == DiscoveryOrigin.SCHEDULED) {
                settingsRow()
                ChapterCheckSettingsTable.update({ ChapterCheckSettingsTable.id eq 1 }) { it[lastScheduledAt] = at }
            }
            prune()
            ChapterCheckRun(id, origin, libraryId, CheckRunState.RUNNING, at)
        }

    override fun record(
        runId: String,
        item: ChapterCheckItem,
    ) = db.write {
        ChapterCheckItemsTable.insert {
            it[ChapterCheckItemsTable.runId] = runId
            it[libraryId] = item.libraryId
            it[title] = item.title
            it[sourceId] = item.sourceId
            it[outcome] = item.outcome.name
            it[reason] = item.reason
            it[discovered] = item.discovered
            it[checkedAt] = item.at
        }
        Unit
    }

    override fun finish(
        runId: String,
        state: CheckRunState,
        at: Long,
    ) = db.write {
        val row = ChapterCheckRunsTable.selectAll().where { ChapterCheckRunsTable.runId eq runId }.singleOrNull() ?: return@write
        if (row[ChapterCheckRunsTable.state] != CheckRunState.RUNNING.name) return@write
        ChapterCheckRunsTable.update({ ChapterCheckRunsTable.id eq row[ChapterCheckRunsTable.id] }) {
            it[ChapterCheckRunsTable.state] = state.name
            it[finishedAt] = at
        }
        Unit
    }

    override fun interruptRunning(at: Long): Int =
        db.write {
            val running = runningRows().map { it[ChapterCheckRunsTable.id] }
            if (running.isEmpty()) return@write 0
            ChapterCheckRunsTable.update({ ChapterCheckRunsTable.id inList running }) {
                it[state] = CheckRunState.INTERRUPTED.name
                it[finishedAt] = at
            }
            running.size
        }

    override fun running(): ChapterCheckRun? = db.read { runningRows().firstOrNull()?.let(::domain) }

    override fun latestFinished(): ChapterCheckRun? =
        db.read {
            ChapterCheckRunsTable
                .selectAll()
                .where { ChapterCheckRunsTable.state neq CheckRunState.RUNNING.name }
                .orderBy(ChapterCheckRunsTable.startedAt to SortOrder.DESC, ChapterCheckRunsTable.id to SortOrder.DESC)
                .limit(1)
                .singleOrNull()
                ?.let(::domain)
        }

    override fun schedules(): Map<String, WorkCheckSchedule> =
        db.read {
            ServerLibraryEntriesTable
                .selectAll()
                .orderBy(ServerLibraryEntriesTable.id to SortOrder.ASC)
                .associate { it[ServerLibraryEntriesTable.libraryId] to schedule(it) }
        }

    override fun schedule(libraryId: String): WorkCheckSchedule =
        db.read { entry(libraryId)?.let(::schedule) ?: WorkCheckSchedule(libraryId) }

    override fun saveSchedule(value: WorkCheckSchedule): WorkCheckSchedule =
        db.write {
            val row = entry(value.libraryId) ?: return@write value
            ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.id eq row[ServerLibraryEntriesTable.id] }) {
                it[checkMode] = value.mode.name
                it[checkFixedDays] = value.fixedDays
                it[checkIntervalDays] = value.intervalDays
                it[nextCheckAt] = value.nextCheckAt
            }
            schedule(checkNotNull(entry(value.libraryId)))
        }

    /** Keeps the latest finished runs; their items go with them. */
    private fun prune() {
        val finished =
            ChapterCheckRunsTable
                .selectAll()
                .orderBy(ChapterCheckRunsTable.startedAt to SortOrder.DESC, ChapterCheckRunsTable.id to SortOrder.DESC)
                .filter { it[ChapterCheckRunsTable.state] != CheckRunState.RUNNING.name }
                .map { it[ChapterCheckRunsTable.id] }
        if (finished.size > KEPT_RUNS) {
            val dropped = finished.drop(KEPT_RUNS)
            ChapterCheckRunsTable.deleteWhere { ChapterCheckRunsTable.id inList dropped }
        }
    }

    private fun settingsRow(): ResultRow = ChapterCheckSettingsTable.selectAll().where { ChapterCheckSettingsTable.id eq 1 }.single()

    private fun runningRows(): List<ResultRow> =
        ChapterCheckRunsTable.selectAll().where { ChapterCheckRunsTable.state eq CheckRunState.RUNNING.name }.toList()

    private fun entry(libraryId: String): ResultRow? =
        ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.libraryId eq libraryId }.singleOrNull()

    private fun schedule(row: ResultRow) =
        WorkCheckSchedule(
            row[ServerLibraryEntriesTable.libraryId],
            CheckIntervalMode.valueOf(row[ServerLibraryEntriesTable.checkMode]),
            row[ServerLibraryEntriesTable.checkFixedDays],
            row[ServerLibraryEntriesTable.checkIntervalDays],
            row[ServerLibraryEntriesTable.nextCheckAt],
        )

    private fun domain(row: ResultRow): ChapterCheckRun {
        val runId = row[ChapterCheckRunsTable.runId]
        return ChapterCheckRun(
            runId,
            DiscoveryOrigin.valueOf(row[ChapterCheckRunsTable.origin]),
            row[ChapterCheckRunsTable.libraryId],
            CheckRunState.valueOf(row[ChapterCheckRunsTable.state]),
            row[ChapterCheckRunsTable.startedAt],
            row[ChapterCheckRunsTable.finishedAt],
            ChapterCheckItemsTable
                .selectAll()
                .where { ChapterCheckItemsTable.runId eq runId }
                .orderBy(ChapterCheckItemsTable.id to SortOrder.ASC)
                .map {
                    ChapterCheckItem(
                        it[ChapterCheckItemsTable.libraryId],
                        it[ChapterCheckItemsTable.title],
                        it[ChapterCheckItemsTable.sourceId],
                        CheckOutcome.valueOf(it[ChapterCheckItemsTable.outcome]),
                        it[ChapterCheckItemsTable.reason],
                        it[ChapterCheckItemsTable.discovered],
                        it[ChapterCheckItemsTable.checkedAt],
                    )
                },
        )
    }

    private companion object {
        const val KEPT_RUNS = 20
    }
}
