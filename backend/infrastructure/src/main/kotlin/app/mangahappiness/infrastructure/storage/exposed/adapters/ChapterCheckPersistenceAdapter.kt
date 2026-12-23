package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.CheckAttempt
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.domain.models.library.ChapterCheckCounts
import app.mangahappiness.domain.models.library.ChapterCheckItem
import app.mangahappiness.domain.models.library.ChapterCheckItemPage
import app.mangahappiness.domain.models.library.ChapterCheckRun
import app.mangahappiness.domain.models.library.ChapterCheckSettings
import app.mangahappiness.domain.models.library.CheckIntervalMode
import app.mangahappiness.domain.models.library.CheckOutcome
import app.mangahappiness.domain.models.library.CheckRunScope
import app.mangahappiness.domain.models.library.CheckRunState
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import app.mangahappiness.domain.models.library.WorkReadingSummary
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.domain.services.ChapterVariantBusinessService
import app.mangahappiness.domain.services.ReadingProgressBusinessService
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterCheckItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterCheckRunsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterCheckSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterProgressTable
import app.mangahappiness.infrastructure.storage.exposed.tables.DownloadedChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.LocalDate

internal class ChapterCheckPersistenceAdapter(
    private val db: BusinessDatabase,
    private val chapters: LibraryChapterRecords = LibraryChapterRecords(),
    private val errorEvents: LibraryUpdateErrorEvents = LibraryUpdateErrorEvents(db),
) : ChapterCheckStore {
    private val updateErrors = LibraryUpdateErrorRecords(errorEvents)

    override fun settings(): ChapterCheckSettings = db.read { settings(settingsRow()) }

    override fun saveSettings(
        value: ChapterCheckSettings,
        anchor: Long?,
    ): ChapterCheckSettings =
        db.write {
            settingsRow()
            ChapterCheckSettingsTable.update({ ChapterCheckSettingsTable.id eq 1 }) {
                it[automaticEnabled] = value.enabled
                it[cronExpression] = value.expression.text
                it[skipUnread] = value.skipUnread
                it[skipNotStarted] = value.skipNotStarted
                it[skipCompleted] = value.skipCompleted
                it[skipCancelled] = value.skipCancelled
                it[skipHiatus] = value.skipHiatus
                if (anchor != null) {
                    it[lastFireSlot] = anchor
                    it[firePending] = false
                }
            }
            settings(settingsRow())
        }

    override fun lastFireSlot(): Long? = db.read { settingsRow()[ChapterCheckSettingsTable.lastFireSlot] }

    override fun firePending(): Boolean = db.read { settingsRow()[ChapterCheckSettingsTable.firePending] }

    override fun markFired(
        slot: Long?,
        pending: Boolean,
    ) = db.write {
        settingsRow()
        ChapterCheckSettingsTable.update({ ChapterCheckSettingsTable.id eq 1 }) {
            if (slot != null) it[lastFireSlot] = slot
            it[firePending] = pending
        }
        Unit
    }

    override fun start(
        id: String,
        origin: DiscoveryOrigin,
        libraryId: String?,
        at: Long,
        planned: List<ChapterCheckItem>,
        scope: CheckRunScope,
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
                it[ChapterCheckRunsTable.scope] = scope.name
            }
            ChapterCheckItemsTable.batchInsert(planned, shouldReturnGeneratedValues = false) { item ->
                this[ChapterCheckItemsTable.runId] = id
                this[ChapterCheckItemsTable.libraryId] = item.libraryId
                this[ChapterCheckItemsTable.title] = item.title
                this[ChapterCheckItemsTable.sourceId] = item.sourceId
                this[ChapterCheckItemsTable.outcome] = CheckOutcome.PENDING.name
                this[ChapterCheckItemsTable.reason] = null
                this[ChapterCheckItemsTable.discovered] = 0
                this[ChapterCheckItemsTable.checkedAt] = at
                this[ChapterCheckItemsTable.httpStatus] = null
                this[ChapterCheckItemsTable.waitingInterventionId] = null
            }
            prune()
            errorEvents.changed()
            ChapterCheckRun(id, origin, libraryId, CheckRunState.RUNNING, at, counts = counts(id), scope = scope)
        }

    override fun record(
        runId: String,
        item: ChapterCheckItem,
        attempt: CheckAttempt?,
    ) = db.write {
        val pending =
            ChapterCheckItemsTable
                .select(ChapterCheckItemsTable.id)
                .where {
                    (ChapterCheckItemsTable.runId eq runId) and (ChapterCheckItemsTable.libraryId eq item.libraryId) and
                        (ChapterCheckItemsTable.outcome eq CheckOutcome.PENDING.name)
                }.orderBy(ChapterCheckItemsTable.id to SortOrder.ASC)
                .limit(1)
                .singleOrNull()
                ?.get(ChapterCheckItemsTable.id)
        if (pending != null) {
            ChapterCheckItemsTable.update({ ChapterCheckItemsTable.id eq pending }) {
                it[outcome] = item.outcome.name
                it[reason] = item.reason
                it[discovered] = item.discovered
                it[checkedAt] = item.at
                it[httpStatus] = item.httpStatus
                it[waitingInterventionId] = attempt?.waitingInterventionId
            }
        } else {
            ChapterCheckItemsTable.insert {
                it[ChapterCheckItemsTable.runId] = runId
                it[libraryId] = item.libraryId
                it[title] = item.title
                it[sourceId] = item.sourceId
                it[outcome] = item.outcome.name
                it[reason] = item.reason
                it[discovered] = item.discovered
                it[checkedAt] = item.at
                it[httpStatus] = item.httpStatus
                it[waitingInterventionId] = attempt?.waitingInterventionId
            }
        }
        attempt?.let { updateErrors.record(item, it) }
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
        errorEvents.changed()
    }

    override fun recoverRunning(at: Long): ChapterCheckRun? =
        db.write {
            val running = runningRows()
            val manual =
                running
                    .filter {
                        it[ChapterCheckRunsTable.origin] != DiscoveryOrigin.SCHEDULED.name
                    }.map { it[ChapterCheckRunsTable.id] }
            if (manual.isNotEmpty()) {
                ChapterCheckRunsTable.update({ ChapterCheckRunsTable.id inList manual }) {
                    it[state] = CheckRunState.INTERRUPTED.name
                    it[finishedAt] = at
                }
            }
            running.firstOrNull { it[ChapterCheckRunsTable.origin] == DiscoveryOrigin.SCHEDULED.name }?.let(::domain)
        }

    override fun pendingWorks(runId: String): List<String> =
        db.read {
            ChapterCheckItemsTable
                .select(ChapterCheckItemsTable.libraryId)
                .where { (ChapterCheckItemsTable.runId eq runId) and (ChapterCheckItemsTable.outcome eq CheckOutcome.PENDING.name) }
                .orderBy(ChapterCheckItemsTable.id to SortOrder.ASC)
                .map { it[ChapterCheckItemsTable.libraryId] }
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

    override fun items(
        runId: String,
        cursor: String?,
        limit: Int,
    ): ChapterCheckItemPage? =
        db.read {
            ChapterCheckRunsTable.selectAll().where { ChapterCheckRunsTable.runId eq runId }.singleOrNull() ?: return@read null
            val after = cursor?.toIntOrNull() ?: 0
            val rows =
                ChapterCheckItemsTable
                    .selectAll()
                    .where { (ChapterCheckItemsTable.runId eq runId) and (ChapterCheckItemsTable.id greater after) }
                    .orderBy(ChapterCheckItemsTable.id to SortOrder.ASC)
                    .limit(limit + 1)
                    .toList()
            val page = rows.take(limit)
            ChapterCheckItemPage(
                page.map(::item),
                if (rows.size > limit) page.last()[ChapterCheckItemsTable.id].toString() else null,
            )
        }

    override fun schedules(): Map<String, WorkCheckSchedule> =
        db.read {
            ServerLibraryEntriesTable
                .selectAll()
                .orderBy(ServerLibraryEntriesTable.id to SortOrder.ASC)
                .associate { it[ServerLibraryEntriesTable.libraryId] to schedule(it) }
        }

    override fun schedule(libraryId: String): WorkCheckSchedule =
        db.read {
            entry(libraryId)?.let(::schedule)
                ?: WorkCheckSchedule(libraryId)
        }

    override fun saveSchedule(value: WorkCheckSchedule): WorkCheckSchedule =
        db.write {
            val row = entry(value.libraryId) ?: return@write value
            ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.id eq row[ServerLibraryEntriesTable.id] }) {
                it[checkMode] = value.mode.name
                it[checkFixedDays] = value.fixedDays
                it[checkIntervalDays] = value.intervalDays
                it[predictedReleaseDate] = value.predictedDate?.toString()
            }
            schedule(checkNotNull(entry(value.libraryId)))
        }

    override fun readingSummaries(libraryIds: Collection<String>): Map<String, WorkReadingSummary> =
        db.read {
            if (libraryIds.isEmpty()) return@read emptyMap()
            val followers =
                (UserLibraryEntriesTable innerJoin UsersTable)
                    .select(UserLibraryEntriesTable.libraryId, UsersTable.id)
                    .where { (UserLibraryEntriesTable.libraryId inList libraryIds) and (UsersTable.disabled eq 0) }
                    .groupBy({ it[UserLibraryEntriesTable.libraryId] }, { it[UsersTable.id] })
            val bindings =
                ServerLibraryEntriesTable
                    .select(ServerLibraryEntriesTable.libraryId, ServerLibraryEntriesTable.sourceId, ServerLibraryEntriesTable.mangaId)
                    .where { ServerLibraryEntriesTable.libraryId inList followers.keys }
                    .associate {
                        it[ServerLibraryEntriesTable.libraryId] to
                            (it[ServerLibraryEntriesTable.sourceId] to it[ServerLibraryEntriesTable.mangaId])
                    }
            val lists = chapters.loadAll(followers.keys)
            val downloads =
                DownloadedChaptersTable
                    .select(DownloadedChaptersTable.libraryId, DownloadedChaptersTable.chapterKey, DownloadedChaptersTable.createdAt)
                    .where { DownloadedChaptersTable.libraryId inList followers.keys }
                    .groupBy { it[DownloadedChaptersTable.libraryId] }
                    .mapValues { (_, rows) ->
                        rows.associate { it[DownloadedChaptersTable.chapterKey] to it[DownloadedChaptersTable.createdAt] }
                    }
            libraryIds.associateWith { libraryId ->
                val users = followers[libraryId].orEmpty()
                val (sourceId, mangaId) = bindings[libraryId] ?: (null to null)
                if (users.isEmpty() || sourceId == null || mangaId == null) return@associateWith WorkReadingSummary(users.size)
                summary(users, sourceId, mangaId, lists[libraryId].orEmpty(), downloads[libraryId].orEmpty())
            }
        }

    /**
     * Reads, inside a transaction, how [users] read the work: a chapter counts as read by the
     * effective progress of its version, with read and unread marks following its chapter key. The
     * variants of one number count as the one chapter the library shows, read by its own progress or a
     * later mark on another variant; [downloads] holds when each chapter key was downloaded, which decides
     * the variant shown. Numbers the source no longer lists do not count.
     */
    private fun summary(
        users: List<Int>,
        sourceId: String,
        mangaId: String,
        list: List<LibraryChapter>,
        downloads: Map<String?, Long>,
    ): WorkReadingSummary {
        val keys = list.mapNotNull { it.key }.distinct()
        val rows =
            ChapterProgressTable
                .selectAll()
                .where {
                    (ChapterProgressTable.userId inList users) and
                        (
                            ((ChapterProgressTable.sourceId eq sourceId) and (ChapterProgressTable.mangaId eq mangaId)) or
                                (ChapterProgressTable.chapterKey inList keys)
                        )
                }.toList()
                .groupBy { it[ChapterProgressTable.userId] }
        val current = list.filter { !it.superseded }.associateBy { it.id }
        val groups =
            ChapterVariantBusinessService
                .groups(
                    current.values.map { it.chapter },
                    available = { current.getValue(it.reference.id).availableAtSource },
                    downloadedAt = { chapter -> current.getValue(chapter.reference.id).key?.let(downloads::get) },
                ).filter { group -> group.variants.any { current.getValue(it.reference.id).availableAtSource } }
        var caughtUp = false
        var started = false
        for (user in users) {
            val own = rows[user].orEmpty()
            if (own.any { it[ChapterProgressTable.state] != ReadingState.UNREAD.wire }) started = true
            val progressOf = { id: String ->
                val key = current.getValue(id).key
                val mine =
                    own.firstOrNull {
                        it[ChapterProgressTable.sourceId] == sourceId && it[ChapterProgressTable.mangaId] == mangaId &&
                            it[ChapterProgressTable.chapterId] == id
                    }
                val others = own.filter { it !== mine && key != null && it[ChapterProgressTable.chapterKey] == key }
                ReadingProgressBusinessService.effective(
                    ChapterIdentity(sourceId, mangaId, id),
                    mine?.let(::progress),
                    others.map(::progress),
                )
            }
            val read =
                groups.all { group ->
                    val shown = group.shown.reference.id
                    val others = group.others.mapNotNull { progressOf(it.reference.id) }
                    ReadingProgressBusinessService
                        .effective(ChapterIdentity(sourceId, mangaId, shown), progressOf(shown), others)
                        ?.read == true
                }
            if (read) caughtUp = true
        }
        return WorkReadingSummary(users.size, caughtUp, started)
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

    private fun settings(row: ResultRow) =
        ChapterCheckSettings(
            row[ChapterCheckSettingsTable.automaticEnabled],
            row[ChapterCheckSettingsTable.cronExpression],
            row[ChapterCheckSettingsTable.skipUnread],
            row[ChapterCheckSettingsTable.skipNotStarted],
            row[ChapterCheckSettingsTable.skipCompleted],
            row[ChapterCheckSettingsTable.skipCancelled],
            row[ChapterCheckSettingsTable.skipHiatus],
        )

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
            row[ServerLibraryEntriesTable.predictedReleaseDate]?.let(LocalDate::parse),
        )

    private fun counts(runId: String): ChapterCheckCounts {
        val outcome = ChapterCheckItemsTable.outcome
        val total = ChapterCheckItemsTable.id.count()
        val byOutcome =
            ChapterCheckItemsTable
                .select(outcome, total)
                .where { ChapterCheckItemsTable.runId eq runId }
                .groupBy(outcome)
                .associate { CheckOutcome.valueOf(it[outcome]) to it[total].toInt() }
        val withNews =
            ChapterCheckItemsTable
                .selectAll()
                .where {
                    (ChapterCheckItemsTable.runId eq runId) and (ChapterCheckItemsTable.outcome eq CheckOutcome.CHECKED.name) and
                        (ChapterCheckItemsTable.discovered greater 0)
                }.count()
                .toInt()
        return ChapterCheckCounts(
            byOutcome[CheckOutcome.CHECKED] ?: 0,
            withNews,
            byOutcome[CheckOutcome.FAILED] ?: 0,
            byOutcome[CheckOutcome.SKIPPED] ?: 0,
            byOutcome[CheckOutcome.PENDING] ?: 0,
        )
    }

    private fun domain(row: ResultRow): ChapterCheckRun {
        val runId = row[ChapterCheckRunsTable.runId]
        return ChapterCheckRun(
            runId,
            DiscoveryOrigin.valueOf(row[ChapterCheckRunsTable.origin]),
            row[ChapterCheckRunsTable.libraryId],
            CheckRunState.valueOf(row[ChapterCheckRunsTable.state]),
            row[ChapterCheckRunsTable.startedAt],
            row[ChapterCheckRunsTable.finishedAt],
            counts(runId),
            CheckRunScope.valueOf(row[ChapterCheckRunsTable.scope]),
        )
    }

    private fun item(row: ResultRow) =
        ChapterCheckItem(
            row[ChapterCheckItemsTable.libraryId],
            row[ChapterCheckItemsTable.title],
            row[ChapterCheckItemsTable.sourceId],
            CheckOutcome.valueOf(row[ChapterCheckItemsTable.outcome]),
            row[ChapterCheckItemsTable.reason],
            row[ChapterCheckItemsTable.discovered],
            row[ChapterCheckItemsTable.checkedAt],
            row[ChapterCheckItemsTable.httpStatus],
        )

    private fun progress(row: ResultRow): ChapterProgress {
        val state = ReadingState.fromWire(row[ChapterProgressTable.state])
        val position =
            if (state == ReadingState.READING) {
                ReadingPosition(
                    checkNotNull(row[ChapterProgressTable.sourcePage]),
                    checkNotNull(row[ChapterProgressTable.part]),
                    checkNotNull(row[ChapterProgressTable.imageIndex]),
                )
            } else {
                null
            }
        return ChapterProgress(
            ChapterIdentity(row[ChapterProgressTable.sourceId], row[ChapterProgressTable.mangaId], row[ChapterProgressTable.chapterId]),
            state,
            position,
            row[ChapterProgressTable.revision],
            row[ChapterProgressTable.updatedAt],
        )
    }

    private companion object {
        const val KEPT_RUNS = 20
    }
}
