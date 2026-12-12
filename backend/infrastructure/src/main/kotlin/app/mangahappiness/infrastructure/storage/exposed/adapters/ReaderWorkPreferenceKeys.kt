package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.infrastructure.storage.exposed.tables.ReaderWorkPreferencesTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Keeps reader customizations with their work across library membership. It runs inside the
 * library write that changes the membership, so the work never loses its customization between
 * two transactions. Migration and detachment keep the entry, so they need no change here.
 */
internal object ReaderWorkPreferenceKeys {
    /** After an add: every user's source-keyed row moves to the entry; an existing entry row wins. */
    fun toEntry(
        sourceId: String,
        mangaId: String,
        libraryId: String,
    ) {
        val rows =
            ReaderWorkPreferencesTable
                .selectAll()
                .where {
                    ReaderWorkPreferencesTable.libraryId.isNull() and (ReaderWorkPreferencesTable.sourceId eq sourceId) and
                        (ReaderWorkPreferencesTable.mangaId eq mangaId)
                }.toList()
        for (row in rows) {
            val id = row[ReaderWorkPreferencesTable.id]
            val user = row[ReaderWorkPreferencesTable.userId]
            val entryRow =
                ReaderWorkPreferencesTable
                    .selectAll()
                    .where { (ReaderWorkPreferencesTable.userId eq user) and (ReaderWorkPreferencesTable.libraryId eq libraryId) }
                    .any()
            if (entryRow) {
                ReaderWorkPreferencesTable.deleteWhere { ReaderWorkPreferencesTable.id eq id }
            } else {
                ReaderWorkPreferencesTable.update({ ReaderWorkPreferencesTable.id eq id }) {
                    it[ReaderWorkPreferencesTable.libraryId] = libraryId
                    it[ReaderWorkPreferencesTable.sourceId] = null
                    it[ReaderWorkPreferencesTable.mangaId] = null
                }
            }
        }
    }

    /**
     * Before a removal: each entry row becomes keyed by the entry's active binding, replacing a
     * source row of the same user; without a binding the rows are dropped.
     */
    fun toSource(
        libraryId: String,
        sourceId: String?,
        mangaId: String?,
    ) {
        val rows = ReaderWorkPreferencesTable.selectAll().where { ReaderWorkPreferencesTable.libraryId eq libraryId }.toList()
        for (row in rows) {
            val id = row[ReaderWorkPreferencesTable.id]
            if (sourceId == null || mangaId == null) {
                ReaderWorkPreferencesTable.deleteWhere { ReaderWorkPreferencesTable.id eq id }
            } else {
                val user = row[ReaderWorkPreferencesTable.userId]
                ReaderWorkPreferencesTable.deleteWhere {
                    (ReaderWorkPreferencesTable.userId eq user) and ReaderWorkPreferencesTable.libraryId.isNull() and
                        (ReaderWorkPreferencesTable.sourceId eq sourceId) and (ReaderWorkPreferencesTable.mangaId eq mangaId)
                }
                ReaderWorkPreferencesTable.update({ ReaderWorkPreferencesTable.id eq id }) {
                    it[ReaderWorkPreferencesTable.libraryId] = null
                    it[ReaderWorkPreferencesTable.sourceId] = sourceId
                    it[ReaderWorkPreferencesTable.mangaId] = mangaId
                }
            }
        }
    }
}
