package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.LibraryCandidate
import app.mangahappiness.application.models.PendingUpdateError
import app.mangahappiness.application.stores.LibraryUpdateErrorStore
import app.mangahappiness.domain.models.library.CheckOutcome
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterCheckItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.LibraryUpdateErrorsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceInstallationsTable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

internal class LibraryUpdateErrorPersistenceAdapter(
    private val db: BusinessDatabase,
    private val events: LibraryUpdateErrorEvents = LibraryUpdateErrorEvents(db),
) : LibraryUpdateErrorStore {
    override fun pending(): List<PendingUpdateError> =
        db.read {
            LibraryUpdateErrorsTable
                .join(ServerLibraryEntriesTable, JoinType.INNER, LibraryUpdateErrorsTable.libraryId, ServerLibraryEntriesTable.libraryId)
                .join(SourceInstallationsTable, JoinType.LEFT, ServerLibraryEntriesTable.sourceId, SourceInstallationsTable.sourceId)
                .select(
                    LibraryUpdateErrorsTable.libraryId,
                    LibraryUpdateErrorsTable.code,
                    LibraryUpdateErrorsTable.httpStatus,
                    LibraryUpdateErrorsTable.failedAt,
                    ServerLibraryEntriesTable.sourceId,
                    ServerLibraryEntriesTable.title,
                    ServerLibraryEntriesTable.sourceCover,
                    ServerLibraryEntriesTable.removalPending,
                    effectiveWorkNsfw,
                ).where { LibraryUpdateErrorsTable.code.isNotNull() }
                .map { row ->
                    val sourceId = row[ServerLibraryEntriesTable.sourceId]
                    PendingUpdateError(
                        LibraryCandidate(
                            row[LibraryUpdateErrorsTable.libraryId],
                            sourceId ?: "unknown",
                            row[ServerLibraryEntriesTable.title],
                            sourceId != null && row[ServerLibraryEntriesTable.sourceCover],
                            row[effectiveWorkNsfw],
                        ),
                        checkNotNull(row[LibraryUpdateErrorsTable.code]),
                        row[LibraryUpdateErrorsTable.httpStatus],
                        checkNotNull(row[LibraryUpdateErrorsTable.failedAt]),
                        sourceId != null && !row[ServerLibraryEntriesTable.removalPending],
                    )
                }
        }

    override fun count(): Int =
        db.read {
            LibraryUpdateErrorsTable
                .selectAll()
                .where { LibraryUpdateErrorsTable.code.isNotNull() }
                .count()
                .toInt()
        }

    override fun clear(
        libraryIds: Collection<String>,
        asOf: Long,
    ): Int =
        db.write {
            val cleared =
                libraryIds.chunked(BATCH).sumOf { batch ->
                    val failed = (LibraryUpdateErrorsTable.libraryId inList batch) and (LibraryUpdateErrorsTable.failedAt lessEq asOf)
                    val waiting =
                        LibraryUpdateErrorsTable.update({ failed and LibraryUpdateErrorsTable.waitingInterventionId.isNotNull() }) {
                            it[code] = null
                            it[httpStatus] = null
                            it[failedAt] = null
                        }
                    waiting + LibraryUpdateErrorsTable.deleteWhere { failed }
                }
            if (cleared > 0) events.changed()
            cleared
        }

    override fun waitingInterventions(): Set<String> =
        db.read {
            val errors =
                LibraryUpdateErrorsTable
                    .select(LibraryUpdateErrorsTable.waitingInterventionId)
                    .where { LibraryUpdateErrorsTable.waitingInterventionId.isNotNull() }
                    .mapNotNull { it[LibraryUpdateErrorsTable.waitingInterventionId] }
            val items =
                ChapterCheckItemsTable
                    .select(ChapterCheckItemsTable.waitingInterventionId)
                    .where { ChapterCheckItemsTable.waitingInterventionId.isNotNull() }
                    .mapNotNull { it[ChapterCheckItemsTable.waitingInterventionId] }
            (errors + items).toSet()
        }

    override fun endWaiting(
        interventionId: String,
        code: String?,
        at: Long,
    ): Set<String> =
        db.write {
            val waitingItems = ChapterCheckItemsTable.waitingInterventionId eq interventionId
            val waitingErrors = LibraryUpdateErrorsTable.waitingInterventionId eq interventionId
            val works =
                ChapterCheckItemsTable.select(ChapterCheckItemsTable.libraryId).where { waitingItems }.map {
                    it[ChapterCheckItemsTable.libraryId]
                } +
                    LibraryUpdateErrorsTable.select(LibraryUpdateErrorsTable.libraryId).where { waitingErrors }.map {
                        it[LibraryUpdateErrorsTable.libraryId]
                    }
            if (works.isEmpty()) return@write emptySet()
            ChapterCheckItemsTable.update({ waitingItems }) {
                if (code != null) {
                    it[outcome] = CheckOutcome.FAILED.name
                    it[reason] = code
                }
                it[waitingInterventionId] = null
            }
            if (code == null) {
                LibraryUpdateErrorsTable.deleteWhere { waitingErrors and LibraryUpdateErrorsTable.code.isNull() }
            }
            LibraryUpdateErrorsTable.update({ waitingErrors }) {
                if (code != null) {
                    it[LibraryUpdateErrorsTable.code] = code
                    it[httpStatus] = null
                    it[failedAt] = at
                }
                it[waitingInterventionId] = null
            }
            events.changed()
            if (code == null) emptySet() else works.toSet()
        }

    private companion object {
        const val BATCH = 400
    }
}
