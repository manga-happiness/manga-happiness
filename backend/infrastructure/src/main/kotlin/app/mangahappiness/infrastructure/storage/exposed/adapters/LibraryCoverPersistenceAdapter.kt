package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.StoredCover
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryCoversTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

internal data class CoverReplacement(
    val cover: StoredCover,
    val previous: StoredCover?,
)

/** Short transactions over `library_covers`; the files are owned by `FileLibraryCoverStore`. */
internal class LibraryCoverPersistenceAdapter(
    private val db: BusinessDatabase,
) {
    fun find(libraryId: String): StoredCover? = db.read { byLibraryId(libraryId)?.let(::domain) }

    fun all(): List<StoredCover> =
        db.read { ServerLibraryCoversTable.selectAll().orderBy(ServerLibraryCoversTable.id to SortOrder.ASC).map(::domain) }

    fun findAll(libraryIds: Collection<String>): List<StoredCover> =
        db.read {
            libraryIds.chunked(500).flatMap { batch ->
                ServerLibraryCoversTable.selectAll().where { ServerLibraryCoversTable.libraryId inList batch }.map(::domain)
            }
        }

    /**
     * Replaces the entry's cover only while the entry exists with the expected binding revision and,
     * for an [automatic] capture, while its cover is not one a person chose.
     * [publish] places the file and runs inside the transaction, so a failure to place it rolls the row back.
     */
    fun replace(
        libraryId: String,
        expectedBindingRevision: Long,
        sha256: String,
        contentType: String,
        bytes: Long,
        sourceCoverUrl: String?,
        storedAt: Long,
        chosen: Boolean,
        automatic: Boolean,
        publish: () -> Unit,
    ): CoverReplacement? =
        db.write {
            val entry =
                ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.libraryId eq libraryId }.singleOrNull()
                    ?: return@write null
            if (entry[ServerLibraryEntriesTable.bindingRevision] != expectedBindingRevision) return@write null
            val current = byLibraryId(libraryId)
            val previous = current?.let(::domain)
            if (automatic && previous?.chosen == true) return@write null
            if (current == null) {
                ServerLibraryCoversTable.insert {
                    it[ServerLibraryCoversTable.libraryId] = libraryId
                    it[ServerLibraryCoversTable.sha256] = sha256
                    it[ServerLibraryCoversTable.contentType] = contentType
                    it[ServerLibraryCoversTable.bytes] = bytes
                    it[ServerLibraryCoversTable.sourceCoverUrl] = sourceCoverUrl
                    it[ServerLibraryCoversTable.storedAt] = storedAt
                    it[ServerLibraryCoversTable.chosen] = chosen
                }
            } else {
                ServerLibraryCoversTable.update({ ServerLibraryCoversTable.id eq current[ServerLibraryCoversTable.id] }) {
                    it[ServerLibraryCoversTable.sha256] = sha256
                    it[ServerLibraryCoversTable.contentType] = contentType
                    it[ServerLibraryCoversTable.bytes] = bytes
                    it[ServerLibraryCoversTable.sourceCoverUrl] = sourceCoverUrl
                    it[ServerLibraryCoversTable.storedAt] = storedAt
                    it[ServerLibraryCoversTable.chosen] = chosen
                }
            }
            val saved = StoredCover(libraryId, sha256, contentType, bytes, sourceCoverUrl, storedAt, chosen)
            publish()
            CoverReplacement(saved, previous)
        }

    fun delete(libraryId: String) =
        db.write {
            ServerLibraryCoversTable.deleteWhere { ServerLibraryCoversTable.libraryId eq libraryId }
            Unit
        }

    fun deleteAll() =
        db.write {
            ServerLibraryCoversTable.deleteAll()
            Unit
        }

    private fun byLibraryId(libraryId: String): ResultRow? =
        ServerLibraryCoversTable.selectAll().where { ServerLibraryCoversTable.libraryId eq libraryId }.singleOrNull()

    private fun domain(row: ResultRow) =
        StoredCover(
            row[ServerLibraryCoversTable.libraryId],
            row[ServerLibraryCoversTable.sha256],
            row[ServerLibraryCoversTable.contentType],
            row[ServerLibraryCoversTable.bytes],
            row[ServerLibraryCoversTable.sourceCoverUrl],
            row[ServerLibraryCoversTable.storedAt],
            row[ServerLibraryCoversTable.chosen],
        )
}
