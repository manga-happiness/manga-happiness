package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.infrastructure.storage.exposed.tables.TrackerLinksTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Keeps tracker links with their work across library membership, inside the library write that
 * changes it. Migration and detachment keep the entry, so the remote work stays linked.
 */
internal object TrackerLinkKeys {
    /** After an add: source-keyed links move to the entry; an entry link of the same connection wins. */
    fun toEntry(
        sourceId: String,
        mangaId: String,
        libraryId: String,
    ) {
        val rows =
            TrackerLinksTable
                .selectAll()
                .where {
                    TrackerLinksTable.libraryId.isNull() and (TrackerLinksTable.sourceId eq sourceId) and
                        (TrackerLinksTable.mangaId eq mangaId)
                }.toList()
        for (row in rows) {
            val id = row[TrackerLinksTable.id]
            val connection = row[TrackerLinksTable.connectionId]
            val entryLink =
                TrackerLinksTable
                    .selectAll()
                    .where { (TrackerLinksTable.connectionId eq connection) and (TrackerLinksTable.libraryId eq libraryId) }
                    .any()
            if (entryLink) {
                TrackerLinksTable.deleteWhere { TrackerLinksTable.id eq id }
            } else {
                TrackerLinksTable.update({ TrackerLinksTable.id eq id }) {
                    it[TrackerLinksTable.libraryId] = libraryId
                    it[TrackerLinksTable.sourceId] = null
                    it[TrackerLinksTable.mangaId] = null
                }
            }
        }
    }

    /** Before a removal: entry links move to the active binding, replacing a source link of the same connection. */
    fun toSource(
        libraryId: String,
        sourceId: String?,
        mangaId: String?,
    ) {
        val rows = TrackerLinksTable.selectAll().where { TrackerLinksTable.libraryId eq libraryId }.toList()
        for (row in rows) {
            val id = row[TrackerLinksTable.id]
            if (sourceId == null || mangaId == null) {
                TrackerLinksTable.deleteWhere { TrackerLinksTable.id eq id }
            } else {
                val connection = row[TrackerLinksTable.connectionId]
                TrackerLinksTable.deleteWhere {
                    (TrackerLinksTable.connectionId eq connection) and TrackerLinksTable.libraryId.isNull() and
                        (TrackerLinksTable.sourceId eq sourceId) and (TrackerLinksTable.mangaId eq mangaId)
                }
                TrackerLinksTable.update({ TrackerLinksTable.id eq id }) {
                    it[TrackerLinksTable.libraryId] = null
                    it[TrackerLinksTable.sourceId] = sourceId
                    it[TrackerLinksTable.mangaId] = mangaId
                }
            }
        }
    }
}
