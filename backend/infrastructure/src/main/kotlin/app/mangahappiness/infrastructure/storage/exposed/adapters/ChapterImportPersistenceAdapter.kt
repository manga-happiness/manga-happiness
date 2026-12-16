package app.mangahappiness.infrastructure.storage.exposed.adapters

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
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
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
            }
            Unit
        }

    override fun session(id: String): ChapterImportSession? = db.read { sessionRow(id)?.let(::session) }

    override fun latest(ownerId: String): ChapterImportSession? =
        db.read {
            ChapterImportSessionsTable
                .selectAll()
                .where {
                    (ChapterImportSessionsTable.ownerId eq ownerId) and
                        (ChapterImportSessionsTable.state neq ImportSessionState.DISCARDED.name)
                }.orderBy(ChapterImportSessionsTable.createdAt to SortOrder.DESC, ChapterImportSessionsTable.id to SortOrder.DESC)
                .limit(1)
                .singleOrNull()
                ?.let(::session)
        }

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
                it[revision] = session.revision + 1
            }
            true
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
        )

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
