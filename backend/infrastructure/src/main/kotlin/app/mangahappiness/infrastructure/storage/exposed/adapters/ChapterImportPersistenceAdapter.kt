package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.ImportItemCounts
import app.mangahappiness.application.models.ImportMoveOutcome
import app.mangahappiness.application.models.ImportPendingSpace
import app.mangahappiness.application.models.ImportQueuedChapter
import app.mangahappiness.application.models.ImportSessionPage
import app.mangahappiness.application.stores.ChapterImportStore
import app.mangahappiness.domain.models.imports.AssignmentOrigin
import app.mangahappiness.domain.models.imports.ChapterImportItem
import app.mangahappiness.domain.models.imports.ChapterImportSession
import app.mangahappiness.domain.models.imports.ImportAssignment
import app.mangahappiness.domain.models.imports.ImportDetection
import app.mangahappiness.domain.models.imports.ImportItemKind
import app.mangahappiness.domain.models.imports.ImportOutcome
import app.mangahappiness.domain.models.imports.ImportResult
import app.mangahappiness.domain.models.imports.ImportSessionState
import app.mangahappiness.domain.models.imports.ImportedChapterIdentity
import app.mangahappiness.domain.models.imports.LocalChapterDraft
import app.mangahappiness.domain.models.imports.SuggestionLayer
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterImportItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterImportSessionsTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/** Chapter import sessions and items; each method is one short transaction. */
internal class ChapterImportPersistenceAdapter(
    private val db: BusinessDatabase,
) : ChapterImportStore {
    override fun create(session: ChapterImportSession) =
        db.write {
            check(sessionRow(session.id) == null) { "Import session already exists" }
            ChapterImportSessionsTable.insert {
                it[publicId] = session.id
                it[ownerId] = session.ownerId
                it[state] = session.state.name
                it[replaceExisting] = session.replaceExisting.bit()
                it[uploadedFiles] = session.uploadedFiles
                it[uploadedBytes] = session.uploadedBytes
                it[revision] = session.revision
                it[createdAt] = session.createdAt
                it[updatedAt] = session.updatedAt
                it[expiresAt] = session.expiresAt
                it[queuePosition] = session.queuePosition
                it[queuedAt] = session.queuedAt
                it[finishedAt] = session.finishedAt
                it[attempt] = session.attempt
            }
            Unit
        }

    override fun session(id: String): ChapterImportSession? = db.read { sessionRow(id)?.let(::session) }

    override fun sessions(): List<ChapterImportSession> =
        db.read {
            ChapterImportSessionsTable
                .selectAll()
                .where { ChapterImportSessionsTable.state neq ImportSessionState.DISCARDED.name }
                .orderBy(ChapterImportSessionsTable.createdAt to SortOrder.ASC, ChapterImportSessionsTable.id to SortOrder.ASC)
                .map(::session)
        }

    override fun update(session: ChapterImportSession): Boolean =
        db.write {
            val stored = sessionRow(session.id) ?: return@write false
            if (stored[ChapterImportSessionsTable.revision] != session.revision ||
                stored[ChapterImportSessionsTable.state] == ImportSessionState.DISCARDED.name ||
                stored[ChapterImportSessionsTable.ownerId] != session.ownerId
            ) {
                return@write false
            }
            ChapterImportSessionsTable.update({ ChapterImportSessionsTable.id eq stored[ChapterImportSessionsTable.id] }) {
                it[state] = session.state.name
                it[replaceExisting] = session.replaceExisting.bit()
                it[uploadedFiles] = session.uploadedFiles
                it[uploadedBytes] = session.uploadedBytes
                it[updatedAt] = session.updatedAt
                it[expiresAt] = session.expiresAt
                it[queuePosition] = session.queuePosition
                it[queuedAt] = session.queuedAt
                it[finishedAt] = session.finishedAt
                it[attempt] = session.attempt
                it[revision] = session.revision + 1
            }
            true
        }

    override fun drafts(ownerId: String): List<ChapterImportSession> =
        db.read {
            ChapterImportSessionsTable
                .selectAll()
                .where { (ChapterImportSessionsTable.ownerId eq ownerId) and (ChapterImportSessionsTable.state inList DRAFTS) }
                .orderBy(ChapterImportSessionsTable.createdAt to SortOrder.DESC, ChapterImportSessionsTable.id to SortOrder.DESC)
                .map(::session)
        }

    override fun queue(): List<ChapterImportSession> = db.read { queueRows().map(::session) }

    override fun history(
        page: Int,
        size: Int,
    ): ImportSessionPage =
        db.read {
            val finished = ChapterImportSessionsTable.state inList FINISHED
            val total =
                ChapterImportSessionsTable
                    .selectAll()
                    .where { finished }
                    .count()
                    .toInt()
            val sessions =
                ChapterImportSessionsTable
                    .selectAll()
                    .where { finished }
                    .orderBy(ChapterImportSessionsTable.finishedAt to SortOrder.DESC, ChapterImportSessionsTable.id to SortOrder.DESC)
                    .limit(size)
                    .offset(((page - 1).toLong() * size))
                    .map(::session)
            ImportSessionPage(sessions, total)
        }

    override fun pendingSpace(ownerId: String): ImportPendingSpace =
        db.read {
            val rows =
                ChapterImportSessionsTable
                    .select(ChapterImportSessionsTable.ownerId, ChapterImportSessionsTable.state, ChapterImportSessionsTable.uploadedBytes)
                    .where { ChapterImportSessionsTable.state inList (OPEN + FINISHED) }
                    .toList()
            ImportPendingSpace(
                rows.sumOf { it[ChapterImportSessionsTable.uploadedBytes] },
                rows
                    .filter {
                        it[ChapterImportSessionsTable.ownerId] == ownerId && it[ChapterImportSessionsTable.state] in DRAFTS
                    }.sumOf { it[ChapterImportSessionsTable.uploadedBytes] },
            )
        }

    override fun enqueue(
        session: ChapterImportSession,
        now: Long,
    ): Boolean =
        db.write {
            val stored = sessionRow(session.id) ?: return@write false
            if (stored[ChapterImportSessionsTable.revision] != session.revision ||
                stored[ChapterImportSessionsTable.state] != session.state.name ||
                session.state !in setOf(ImportSessionState.REVIEW, ImportSessionState.DONE)
            ) {
                return@write false
            }
            val last = queueRows().mapNotNull { it[ChapterImportSessionsTable.queuePosition] }.maxOrNull() ?: -1
            ChapterImportSessionsTable.update({ ChapterImportSessionsTable.id eq stored[ChapterImportSessionsTable.id] }) {
                it[state] = ImportSessionState.QUEUED.name
                it[replaceExisting] = session.replaceExisting.bit()
                it[queuePosition] = last + 1
                it[queuedAt] = now
                it[finishedAt] = null
                it[updatedAt] = now
                it[revision] = session.revision + 1
            }
            true
        }

    override fun move(
        id: String,
        after: String?,
    ): ImportMoveOutcome =
        db.write {
            val rows = queueRows()
            val moved = rows.firstOrNull { it[ChapterImportSessionsTable.publicId] == id } ?: return@write ImportMoveOutcome.CHANGED
            if (moved[ChapterImportSessionsTable.state] == ImportSessionState.APPLYING.name) return@write ImportMoveOutcome.RUNNING
            val running = rows.filter { it[ChapterImportSessionsTable.state] == ImportSessionState.APPLYING.name }
            val waiting = (rows - running.toSet()).filter { it[ChapterImportSessionsTable.publicId] != id }.toMutableList()
            val index =
                when {
                    after == null || running.any { it[ChapterImportSessionsTable.publicId] == after } -> {
                        0
                    }

                    else -> {
                        val anchor = waiting.indexOfFirst { it[ChapterImportSessionsTable.publicId] == after }
                        if (anchor < 0) return@write ImportMoveOutcome.CHANGED
                        anchor + 1
                    }
                }
            waiting.add(index, moved)
            // The session being applied keeps the first place; the others follow in their new order.
            (running + waiting).forEachIndexed { position, row ->
                if (row[ChapterImportSessionsTable.queuePosition] != position) {
                    ChapterImportSessionsTable.update({ ChapterImportSessionsTable.id eq row[ChapterImportSessionsTable.id] }) {
                        it[queuePosition] = position
                        it[revision] = row[ChapterImportSessionsTable.revision] + 1
                    }
                }
            }
            ImportMoveOutcome.MOVED
        }

    override fun removeFinished(id: String): Boolean =
        db.write {
            ChapterImportSessionsTable.deleteWhere {
                (ChapterImportSessionsTable.publicId eq id) and (ChapterImportSessionsTable.state inList FINISHED)
            } > 0
        }

    override fun clearHistory(): List<String> =
        db.write {
            val finished = ChapterImportSessionsTable.state inList FINISHED
            val ids =
                ChapterImportSessionsTable
                    .select(ChapterImportSessionsTable.publicId)
                    .where { finished }
                    .map { it[ChapterImportSessionsTable.publicId] }
            ChapterImportSessionsTable.deleteWhere { finished }
            ids
        }

    override fun counts(sessionIds: List<String>): Map<String, ImportItemCounts> =
        db.read {
            if (sessionIds.isEmpty()) return@read emptyMap()
            val session = ChapterImportItemsTable.sessionId
            val outcome = ChapterImportItemsTable.outcome
            val marked = ChapterImportItemsTable.marked
            val reason = ChapterImportItemsTable.outcomeReason
            val total = ChapterImportItemsTable.id.count()
            val groups =
                ChapterImportItemsTable
                    .select(session, outcome, marked, reason, total)
                    .where { session inList sessionIds }
                    .groupBy(session, outcome, marked, reason)
                    .toList()
                    .groupBy { it[session] }
            val works =
                ChapterImportItemsTable
                    .select(session, ChapterImportItemsTable.libraryId)
                    .where { (session inList sessionIds) and (marked eq 1) and ChapterImportItemsTable.libraryId.isNotNull() }
                    .withDistinct()
                    .groupBy({ it[session] }, { checkNotNull(it[ChapterImportItemsTable.libraryId]) })
            sessionIds.associateWith { id ->
                val rows = groups[id].orEmpty()
                ImportItemCounts(
                    items = rows.sumOf { it[total].toInt() },
                    marked = rows.filter { it[marked] == 1 }.sumOf { it[total].toInt() },
                    handled = rows.filter { it[marked] == 1 && it[outcome] != null }.sumOf { it[total].toInt() },
                    outcomes =
                        rows
                            .filter { it[outcome] != null }
                            .groupBy { ImportOutcome.valueOf(checkNotNull(it[outcome])) }
                            .mapValues { (_, values) -> values.sumOf { it[total].toInt() } },
                    reasons =
                        rows
                            .filter { it[outcome] != null && it[reason] != null }
                            .groupBy { ImportOutcome.valueOf(checkNotNull(it[outcome])) }
                            .mapValues { (_, values) ->
                                values
                                    .groupBy { checkNotNull(it[reason]) }
                                    .mapValues { (_, same) -> same.sumOf { it[total].toInt() } }
                            },
                    libraryIds = works[id].orEmpty().sorted(),
                )
            }
        }

    override fun queuedChapters(
        libraryIds: Set<String>,
        except: String,
    ): List<ImportQueuedChapter> =
        db.read {
            if (libraryIds.isEmpty()) return@read emptyList()
            (ChapterImportItemsTable innerJoin ChapterImportSessionsTable)
                .select(ChapterImportItemsTable.sessionId, ChapterImportItemsTable.libraryId, ChapterImportItemsTable.chapterId)
                .where {
                    (ChapterImportItemsTable.libraryId inList libraryIds) and ChapterImportItemsTable.chapterId.isNotNull() and
                        (ChapterImportItemsTable.marked eq 1) and ChapterImportItemsTable.invalidReason.isNull() and
                        ChapterImportItemsTable.outcome.isNull() and (ChapterImportItemsTable.localChapter eq 0) and
                        (ChapterImportItemsTable.sessionId neq except) and (ChapterImportSessionsTable.state inList QUEUE)
                }.map {
                    ImportQueuedChapter(
                        it[ChapterImportItemsTable.sessionId],
                        checkNotNull(it[ChapterImportItemsTable.libraryId]),
                        checkNotNull(it[ChapterImportItemsTable.chapterId]),
                    )
                }
        }

    override fun items(sessionId: String): List<ChapterImportItem> =
        db.read {
            ChapterImportItemsTable
                .selectAll()
                .where { ChapterImportItemsTable.sessionId eq sessionId }
                .orderBy(ChapterImportItemsTable.position to SortOrder.ASC)
                .map(::item)
        }

    override fun replaceItems(
        sessionId: String,
        items: List<ChapterImportItem>,
    ) = db.write {
        require(items.all { it.sessionId == sessionId })
        ChapterImportItemsTable.deleteWhere { ChapterImportItemsTable.sessionId eq sessionId }
        ChapterImportItemsTable.batchInsert(items, shouldReturnGeneratedValues = false) { item -> writeColumns(item) }
        Unit
    }

    override fun updateItems(items: List<ChapterImportItem>) {
        if (items.isEmpty()) return
        db.write {
            val stored =
                ChapterImportItemsTable
                    .selectAll()
                    .where { ChapterImportItemsTable.publicId inList items.map { it.id } }
                    .associateBy { it[ChapterImportItemsTable.publicId] }
            for (item in items) {
                val row = stored[item.id] ?: continue
                if (row[ChapterImportItemsTable.sessionId] != item.sessionId) continue
                ChapterImportItemsTable.update({ ChapterImportItemsTable.id eq row[ChapterImportItemsTable.id] }) { it.writeColumns(item) }
            }
        }
    }

    override fun discard(
        sessionId: String,
        now: Long,
    ): Boolean =
        db.write {
            val stored = sessionRow(sessionId) ?: return@write false
            if (stored[ChapterImportSessionsTable.state] == ImportSessionState.DISCARDED.name) return@write false
            ChapterImportItemsTable.deleteWhere { ChapterImportItemsTable.sessionId eq sessionId }
            ChapterImportSessionsTable.update({ ChapterImportSessionsTable.id eq stored[ChapterImportSessionsTable.id] }) {
                it[state] = ImportSessionState.DISCARDED.name
                it[updatedAt] = now
                it[revision] = stored[ChapterImportSessionsTable.revision] + 1
            }
            true
        }

    private fun sessionRow(id: String): ResultRow? =
        ChapterImportSessionsTable.selectAll().where { ChapterImportSessionsTable.publicId eq id }.singleOrNull()

    private fun session(row: ResultRow) =
        ChapterImportSession(
            row[ChapterImportSessionsTable.publicId],
            row[ChapterImportSessionsTable.ownerId],
            ImportSessionState.valueOf(row[ChapterImportSessionsTable.state]),
            row[ChapterImportSessionsTable.replaceExisting] == 1,
            row[ChapterImportSessionsTable.uploadedFiles],
            row[ChapterImportSessionsTable.uploadedBytes],
            row[ChapterImportSessionsTable.revision],
            row[ChapterImportSessionsTable.createdAt],
            row[ChapterImportSessionsTable.updatedAt],
            row[ChapterImportSessionsTable.expiresAt],
            row[ChapterImportSessionsTable.queuePosition],
            row[ChapterImportSessionsTable.queuedAt],
            row[ChapterImportSessionsTable.finishedAt],
            row[ChapterImportSessionsTable.attempt],
        )

    private fun queueRows(): List<ResultRow> =
        ChapterImportSessionsTable
            .selectAll()
            .where { ChapterImportSessionsTable.state inList QUEUE }
            .orderBy(ChapterImportSessionsTable.queuePosition to SortOrder.ASC, ChapterImportSessionsTable.id to SortOrder.ASC)
            .toList()

    private fun item(row: ResultRow): ChapterImportItem {
        val sourceId = row[ChapterImportItemsTable.detectedSourceId]
        val mangaId = row[ChapterImportItemsTable.detectedMangaId]
        val chapterId = row[ChapterImportItemsTable.detectedChapterId]
        val identity =
            if (sourceId != null && mangaId != null && chapterId != null) {
                ImportedChapterIdentity(
                    sourceId,
                    mangaId,
                    chapterId,
                    row[ChapterImportItemsTable.detectedNumber],
                    row[ChapterImportItemsTable.detectedChapterKey],
                )
            } else {
                null
            }
        val outcome = row[ChapterImportItemsTable.outcome]
        return ChapterImportItem(
            id = row[ChapterImportItemsTable.publicId],
            sessionId = row[ChapterImportItemsTable.sessionId],
            position = row[ChapterImportItemsTable.position],
            path = row[ChapterImportItemsTable.path],
            kind = ImportItemKind.valueOf(row[ChapterImportItemsTable.kind]),
            bytes = row[ChapterImportItemsTable.bytes],
            imageCount = row[ChapterImportItemsTable.imageCount],
            invalidReason = row[ChapterImportItemsTable.invalidReason],
            detection =
                ImportDetection(
                    identity,
                    row[ChapterImportItemsTable.comicSeries],
                    row[ChapterImportItemsTable.comicNumber],
                    row[ChapterImportItemsTable.folderTitle],
                    row[ChapterImportItemsTable.chapterName],
                    row[ChapterImportItemsTable.comicTitle],
                ),
            suggestedLibraryId = row[ChapterImportItemsTable.suggestedLibraryId],
            suggestionLayer = row[ChapterImportItemsTable.suggestionLayer]?.let(SuggestionLayer::valueOf),
            assignment =
                row[ChapterImportItemsTable.libraryId]?.let {
                    ImportAssignment(
                        it,
                        row[ChapterImportItemsTable.chapterId],
                        AssignmentOrigin.valueOf(checkNotNull(row[ChapterImportItemsTable.assignedBy])),
                        row[ChapterImportItemsTable.chapterChosen] == 1,
                        if (row[ChapterImportItemsTable.localChapter] == 1) {
                            LocalChapterDraft(
                                row[ChapterImportItemsTable.localNumber],
                                checkNotNull(row[ChapterImportItemsTable.localName]),
                            )
                        } else {
                            null
                        },
                    )
                },
            marked = row[ChapterImportItemsTable.marked] == 1,
            result =
                outcome?.let {
                    ImportResult(ImportOutcome.valueOf(it), row[ChapterImportItemsTable.outcomeReason], row[ChapterImportItemsTable.jobId])
                },
            adoptionJobId = row[ChapterImportItemsTable.adoptionJobId],
        )
    }
}

private val DRAFTS = ImportSessionState.entries.filter { it.draft }.map { it.name }
private val QUEUE = ImportSessionState.entries.filter { it.queued }.map { it.name }
private val FINISHED = ImportSessionState.entries.filter { it.finished }.map { it.name }
private val OPEN = ImportSessionState.entries.filter { it.open }.map { it.name }

/** Every column of an item row, for an insert or for an update that replaces the whole row. */
private fun UpdateBuilder<*>.writeColumns(item: ChapterImportItem) {
    val identity = item.detection.identity
    this[ChapterImportItemsTable.publicId] = item.id
    this[ChapterImportItemsTable.sessionId] = item.sessionId
    this[ChapterImportItemsTable.position] = item.position
    this[ChapterImportItemsTable.path] = item.path
    this[ChapterImportItemsTable.kind] = item.kind.name
    this[ChapterImportItemsTable.bytes] = item.bytes
    this[ChapterImportItemsTable.imageCount] = item.imageCount
    this[ChapterImportItemsTable.invalidReason] = item.invalidReason
    this[ChapterImportItemsTable.detectedSourceId] = identity?.sourceId
    this[ChapterImportItemsTable.detectedMangaId] = identity?.mangaId
    this[ChapterImportItemsTable.detectedChapterId] = identity?.chapterId
    this[ChapterImportItemsTable.detectedNumber] = identity?.number
    this[ChapterImportItemsTable.detectedChapterKey] = identity?.key
    this[ChapterImportItemsTable.comicSeries] = item.detection.comicSeries
    this[ChapterImportItemsTable.comicNumber] = item.detection.comicNumber
    this[ChapterImportItemsTable.comicTitle] = item.detection.comicTitle
    this[ChapterImportItemsTable.folderTitle] = item.detection.folderTitle
    this[ChapterImportItemsTable.chapterName] = item.detection.chapterName
    this[ChapterImportItemsTable.suggestedLibraryId] = item.suggestedLibraryId
    this[ChapterImportItemsTable.suggestionLayer] = item.suggestionLayer?.name
    this[ChapterImportItemsTable.libraryId] = item.assignment?.libraryId
    this[ChapterImportItemsTable.chapterId] = item.assignment?.chapterId
    this[ChapterImportItemsTable.assignedBy] = item.assignment?.origin?.name
    this[ChapterImportItemsTable.chapterChosen] = (item.assignment?.chapterChosen == true).bit()
    val local = item.assignment?.local
    this[ChapterImportItemsTable.localChapter] = (local != null).bit()
    this[ChapterImportItemsTable.localNumber] = local?.number
    this[ChapterImportItemsTable.localName] = local?.name
    this[ChapterImportItemsTable.marked] = item.marked.bit()
    this[ChapterImportItemsTable.outcome] = item.result?.outcome?.name
    this[ChapterImportItemsTable.outcomeReason] = item.result?.reason
    this[ChapterImportItemsTable.jobId] = item.result?.jobId
    this[ChapterImportItemsTable.adoptionJobId] = item.adoptionJobId
}
