package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.ChapterMaintenanceStartResult
import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceItem
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceOutcome
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterMaintenanceItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterMaintenanceRunCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterMaintenanceRunsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadedChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntryCategoriesTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * [ChapterMaintenanceStore] over the three `chapter_maintenance_*` tables. Every write goes through
 * [BusinessDatabase.write] (which first takes the writer row) and checks what it changes in the same
 * transaction: the item update is conditional on `PENDING` and on an active run, and the run update
 * on its state, both verifying the affected row count before the counters and revision move. The
 * parameters of a run are stored in the columns of its kind (`image_format`, `image_quality` and
 * `image_source_formats`, or `container_format`), the others stay null.
 */
internal class ChapterMaintenancePersistenceAdapter(
    private val db: BusinessDatabase,
) : ChapterMaintenanceStore {
    override fun start(
        id: String,
        task: ChapterMaintenanceTask,
        categoryIds: Set<String>,
        requestedBy: String?,
        at: Long,
    ): ChapterMaintenanceStartResult =
        db.write {
            activeRow()?.let { return@write ChapterMaintenanceStartResult.Busy(domain(it)) }
            if (categoryIds.isNotEmpty()) {
                val known =
                    ServerCategoriesTable
                        .select(ServerCategoriesTable.categoryId)
                        .where { ServerCategoriesTable.categoryId inList categoryIds }
                        .map { it[ServerCategoriesTable.categoryId] }
                        .toSet()
                if (known != categoryIds) return@write ChapterMaintenanceStartResult.UnknownCategories(categoryIds - known)
            }
            val revision = maxRevision() + 1
            // Only the latest finished run of each kind is kept; their categories and items go with them.
            ChapterMaintenanceRunsTable.deleteWhere {
                (ChapterMaintenanceRunsTable.kind eq task.kind.name) and
                    (ChapterMaintenanceRunsTable.state notInList ChapterMaintenanceRunsTable.activeStates)
            }
            val chapters = scope(categoryIds)
            ChapterMaintenanceRunsTable.insert {
                it[runId] = id
                it[kind] = task.kind.name
                it[imageFormat] = (task as? ChapterMaintenanceTask.ImageFormat)?.encoding?.storedFormat()
                it[imageQuality] = (task as? ChapterMaintenanceTask.ImageFormat)?.encoding?.storedQuality()
                it[imageSourceFormats] = (task as? ChapterMaintenanceTask.ImageFormat)?.sources?.let(::sourceFormatsColumn)
                it[containerFormat] = (task as? ChapterMaintenanceTask.Container)?.target?.name
                it[state] = ChapterMaintenanceState.RUNNING.name
                it[total] = chapters.size
                it[converted] = 0
                it[already] = 0
                it[failed] = 0
                it[ChapterMaintenanceRunsTable.revision] = revision
                it[startedAt] = at
                it[finishedAt] = null
                it[ChapterMaintenanceRunsTable.requestedBy] = requestedBy
            }
            ChapterMaintenanceRunCategoriesTable.batchInsert(categoryIds.sorted(), shouldReturnGeneratedValues = false) { category ->
                this[ChapterMaintenanceRunCategoriesTable.runId] = id
                this[ChapterMaintenanceRunCategoriesTable.categoryId] = category
            }
            ChapterMaintenanceItemsTable.batchInsert(
                chapters.withIndex().toList(),
                shouldReturnGeneratedValues = false,
            ) { (index, chapter) ->
                this[ChapterMaintenanceItemsTable.runId] = id
                this[ChapterMaintenanceItemsTable.downloadId] = chapter
                this[ChapterMaintenanceItemsTable.position] = index
                this[ChapterMaintenanceItemsTable.outcome] = ChapterMaintenanceOutcome.PENDING.name
                this[ChapterMaintenanceItemsTable.code] = null
            }
            ChapterMaintenanceStartResult.Started(domain(checkNotNull(runRow(id))))
        }

    override fun current(kind: ChapterMaintenanceKind): ChapterMaintenanceRun? =
        db.read {
            (
                activeRow()?.takeIf { it[ChapterMaintenanceRunsTable.kind] == kind.name } ?: ChapterMaintenanceRunsTable
                    .selectAll()
                    .where { ChapterMaintenanceRunsTable.kind eq kind.name }
                    .orderBy(ChapterMaintenanceRunsTable.startedAt to SortOrder.DESC, ChapterMaintenanceRunsTable.id to SortOrder.DESC)
                    .limit(1)
                    .singleOrNull()
            )?.let(::domain)
        }

    override fun active(): ChapterMaintenanceRun? = db.read { activeRow()?.let(::domain) }

    override fun revision(): Long = db.read { maxRevision() }

    override fun nextPending(runId: String): ChapterMaintenanceItem? =
        db.read {
            if (activeRow()?.get(ChapterMaintenanceRunsTable.runId) != runId) return@read null
            ChapterMaintenanceItemsTable
                .selectAll()
                .where {
                    (ChapterMaintenanceItemsTable.runId eq runId) and
                        (ChapterMaintenanceItemsTable.outcome eq ChapterMaintenanceOutcome.PENDING.name)
                }.orderBy(ChapterMaintenanceItemsTable.position to SortOrder.ASC)
                .limit(1)
                .singleOrNull()
                ?.let(::item)
        }

    override fun items(runId: String): List<ChapterMaintenanceItem> =
        db.read {
            ChapterMaintenanceItemsTable
                .selectAll()
                .where { ChapterMaintenanceItemsTable.runId eq runId }
                .orderBy(ChapterMaintenanceItemsTable.position to SortOrder.ASC)
                .map(::item)
        }

    override fun finishItem(
        runId: String,
        downloadId: String,
        outcome: ChapterMaintenanceOutcome,
        code: String?,
    ): ChapterMaintenanceRun? {
        require(outcome != ChapterMaintenanceOutcome.PENDING) { "An item finishes with a final outcome" }
        require((code != null) == (outcome == ChapterMaintenanceOutcome.FAILED)) { "Only a failed item has a code" }
        return db.write {
            val run = activeRow()?.takeIf { it[ChapterMaintenanceRunsTable.runId] == runId } ?: return@write null
            val finished =
                ChapterMaintenanceItemsTable.update({
                    (ChapterMaintenanceItemsTable.runId eq runId) and (ChapterMaintenanceItemsTable.downloadId eq downloadId) and
                        (ChapterMaintenanceItemsTable.outcome eq ChapterMaintenanceOutcome.PENDING.name)
                }) {
                    it[ChapterMaintenanceItemsTable.outcome] = outcome.name
                    it[ChapterMaintenanceItemsTable.code] = code
                }
            if (finished != 1) return@write null
            val counter =
                when (outcome) {
                    ChapterMaintenanceOutcome.CONVERTED -> ChapterMaintenanceRunsTable.converted
                    ChapterMaintenanceOutcome.ALREADY -> ChapterMaintenanceRunsTable.already
                    else -> ChapterMaintenanceRunsTable.failed
                }
            val revision = maxRevision() + 1
            val counted =
                ChapterMaintenanceRunsTable.update({
                    (ChapterMaintenanceRunsTable.id eq run[ChapterMaintenanceRunsTable.id]) and
                        (ChapterMaintenanceRunsTable.state inList ChapterMaintenanceRunsTable.activeStates) and
                        (counter eq run[counter])
                }) {
                    it[counter] = run[counter] + 1
                    it[ChapterMaintenanceRunsTable.revision] = revision
                }
            check(counted == 1) { "The maintenance run changed under its item" }
            domain(checkNotNull(runRow(runId)))
        }
    }

    override fun requestCancel(): ChapterMaintenanceRun? =
        db.write {
            val run = activeRow() ?: return@write null
            if (run[ChapterMaintenanceRunsTable.state] == ChapterMaintenanceState.RUNNING.name) {
                val revision = maxRevision() + 1
                val changed =
                    ChapterMaintenanceRunsTable.update({
                        (ChapterMaintenanceRunsTable.id eq run[ChapterMaintenanceRunsTable.id]) and
                            (ChapterMaintenanceRunsTable.state eq ChapterMaintenanceState.RUNNING.name)
                    }) {
                        it[state] = ChapterMaintenanceState.CANCELLING.name
                        it[ChapterMaintenanceRunsTable.revision] = revision
                    }
                check(changed == 1) { "The maintenance run changed while it was cancelled" }
            }
            domain(checkNotNull(runRow(run[ChapterMaintenanceRunsTable.runId])))
        }

    override fun finish(
        runId: String,
        state: ChapterMaintenanceState,
        at: Long,
    ): ChapterMaintenanceRun? {
        require(!state.active) { "A run finishes in a final state" }
        return db.write {
            val revision = maxRevision() + 1
            val changed =
                ChapterMaintenanceRunsTable.update({
                    (ChapterMaintenanceRunsTable.runId eq runId) and
                        (ChapterMaintenanceRunsTable.state inList ChapterMaintenanceRunsTable.activeStates)
                }) {
                    it[ChapterMaintenanceRunsTable.state] = state.name
                    it[finishedAt] = at
                    it[ChapterMaintenanceRunsTable.revision] = revision
                }
            if (changed != 1) null else domain(checkNotNull(runRow(runId)))
        }
    }

    /**
     * The downloaded chapters of a new run of any kind, oldest record first: every one without
     * categories, else those linked to a server library work in at least one of [categoryIds].
     */
    private fun scope(categoryIds: Set<String>): List<String> {
        val all = DownloadedChaptersTable.select(DownloadedChaptersTable.downloadId)
        val query =
            if (categoryIds.isEmpty()) {
                all
            } else {
                val works =
                    ServerLibraryEntryCategoriesTable
                        .select(ServerLibraryEntryCategoriesTable.libraryId)
                        .where { ServerLibraryEntryCategoriesTable.categoryId inList categoryIds }
                        .map { it[ServerLibraryEntryCategoriesTable.libraryId] }
                        .toSet()
                all.where { DownloadedChaptersTable.libraryId inList works }
            }
        return query.orderBy(DownloadedChaptersTable.id to SortOrder.ASC).map { it[DownloadedChaptersTable.downloadId] }
    }

    /** The greatest revision of every run, whatever its kind, so revisions never go back across kinds. */
    private fun maxRevision(): Long =
        ChapterMaintenanceRunsTable
            .select(ChapterMaintenanceRunsTable.revision)
            .orderBy(ChapterMaintenanceRunsTable.revision to SortOrder.DESC)
            .limit(1)
            .singleOrNull()
            ?.get(ChapterMaintenanceRunsTable.revision) ?: 0

    private fun activeRow(): ResultRow? =
        ChapterMaintenanceRunsTable
            .selectAll()
            .where { ChapterMaintenanceRunsTable.state inList ChapterMaintenanceRunsTable.activeStates }
            .singleOrNull()

    private fun runRow(runId: String): ResultRow? =
        ChapterMaintenanceRunsTable.selectAll().where { ChapterMaintenanceRunsTable.runId eq runId }.singleOrNull()

    private fun item(row: ResultRow) =
        ChapterMaintenanceItem(
            row[ChapterMaintenanceItemsTable.downloadId],
            row[ChapterMaintenanceItemsTable.position],
            ChapterMaintenanceOutcome.valueOf(row[ChapterMaintenanceItemsTable.outcome]),
            row[ChapterMaintenanceItemsTable.code],
        )

    private fun task(row: ResultRow): ChapterMaintenanceTask =
        when (ChapterMaintenanceKind.valueOf(row[ChapterMaintenanceRunsTable.kind])) {
            ChapterMaintenanceKind.IMAGE_FORMAT -> {
                ChapterMaintenanceTask.ImageFormat(
                    storedImageEncoding(
                        checkNotNull(row[ChapterMaintenanceRunsTable.imageFormat]),
                        row[ChapterMaintenanceRunsTable.imageQuality],
                    ),
                    storedSourceFormats(row[ChapterMaintenanceRunsTable.imageSourceFormats]),
                )
            }

            ChapterMaintenanceKind.CONTAINER -> {
                ChapterMaintenanceTask.Container(OutputFormat.valueOf(checkNotNull(row[ChapterMaintenanceRunsTable.containerFormat])))
            }
        }

    private fun domain(row: ResultRow): ChapterMaintenanceRun {
        val runId = row[ChapterMaintenanceRunsTable.runId]
        return ChapterMaintenanceRun(
            id = runId,
            task = task(row),
            categoryIds =
                ChapterMaintenanceRunCategoriesTable
                    .select(ChapterMaintenanceRunCategoriesTable.categoryId)
                    .where { ChapterMaintenanceRunCategoriesTable.runId eq runId }
                    .orderBy(ChapterMaintenanceRunCategoriesTable.categoryId to SortOrder.ASC)
                    .map { it[ChapterMaintenanceRunCategoriesTable.categoryId] },
            state = ChapterMaintenanceState.valueOf(row[ChapterMaintenanceRunsTable.state]),
            total = row[ChapterMaintenanceRunsTable.total],
            converted = row[ChapterMaintenanceRunsTable.converted],
            already = row[ChapterMaintenanceRunsTable.already],
            failed = row[ChapterMaintenanceRunsTable.failed],
            revision = row[ChapterMaintenanceRunsTable.revision],
            startedAt = row[ChapterMaintenanceRunsTable.startedAt],
            finishedAt = row[ChapterMaintenanceRunsTable.finishedAt],
            requestedBy = row[ChapterMaintenanceRunsTable.requestedBy],
        )
    }
}
