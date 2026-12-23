package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.CheckAttempt
import app.mangahappiness.domain.models.library.ChapterCheckItem
import app.mangahappiness.infrastructure.storage.exposed.tables.LibraryUpdateErrorsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update

/** Writes the pending update error of a work inside the caller's transaction. */
internal class LibraryUpdateErrorRecords(
    private val events: LibraryUpdateErrorEvents,
) {
    /**
     * Records how [attempt] left the work of [item]: failed for the item's reason, replacing an
     * earlier failure, or waiting for a verification, keeping it. An attempt overtaken by an update
     * of the chapter list, a migration or the removal of the work records nothing.
     */
    fun record(
        item: ChapterCheckItem,
        attempt: CheckAttempt,
    ) {
        val entry =
            ServerLibraryEntriesTable
                .select(ServerLibraryEntriesTable.bindingRevision, ServerLibraryEntriesTable.chaptersObtainedAt)
                .where { ServerLibraryEntriesTable.libraryId eq item.libraryId }
                .singleOrNull() ?: return
        val updatedAt = entry[ServerLibraryEntriesTable.chaptersObtainedAt]
        if (entry[ServerLibraryEntriesTable.bindingRevision] != attempt.bindingRevision) return
        if (updatedAt != null && updatedAt > attempt.startedAt) return
        if (attempt.waitingInterventionId == null) {
            val updated =
                LibraryUpdateErrorsTable.update({ LibraryUpdateErrorsTable.libraryId eq item.libraryId }) {
                    it[code] = checkNotNull(item.reason)
                    it[httpStatus] = item.httpStatus
                    it[failedAt] = item.at
                    it[waitingInterventionId] = null
                }
            if (updated == 0) {
                LibraryUpdateErrorsTable.insert {
                    it[libraryId] = item.libraryId
                    it[code] = checkNotNull(item.reason)
                    it[httpStatus] = item.httpStatus
                    it[failedAt] = item.at
                    it[waitingInterventionId] = null
                }
            }
        } else {
            val updated =
                LibraryUpdateErrorsTable.update({ LibraryUpdateErrorsTable.libraryId eq item.libraryId }) {
                    it[waitingInterventionId] = attempt.waitingInterventionId
                }
            if (updated == 0) {
                LibraryUpdateErrorsTable.insert {
                    it[libraryId] = item.libraryId
                    it[code] = null
                    it[httpStatus] = null
                    it[failedAt] = null
                    it[waitingInterventionId] = attempt.waitingInterventionId
                }
            }
        }
        events.changed()
    }

    /** Deletes the error of [libraryId], and what it waits for, after its list was updated or the work moved or left. */
    fun delete(libraryId: String) {
        val deleted = LibraryUpdateErrorsTable.deleteWhere { LibraryUpdateErrorsTable.libraryId eq libraryId }
        if (deleted > 0) events.changed()
    }
}
