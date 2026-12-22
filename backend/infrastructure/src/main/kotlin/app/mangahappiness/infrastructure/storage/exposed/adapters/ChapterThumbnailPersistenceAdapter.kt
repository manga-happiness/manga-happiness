package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.StoredChapterThumbnail
import app.mangahappiness.infrastructure.storage.CatalogJson
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChapterThumbnailsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/** Short transactions over `server_library_chapter_thumbnails`; the files are owned by `FileChapterThumbnailStore`. */
internal class ChapterThumbnailPersistenceAdapter(
    private val db: BusinessDatabase,
) {
    fun find(
        libraryId: String,
        chapterId: String,
    ): StoredChapterThumbnail? = db.read { row(libraryId, chapterId)?.let(::domain) }

    fun ofWork(libraryId: String): List<StoredChapterThumbnail> =
        db.read {
            ServerLibraryChapterThumbnailsTable
                .selectAll()
                .where { ServerLibraryChapterThumbnailsTable.libraryId eq libraryId }
                .map(::domain)
        }

    /** The content hashes every stored thumbnail references. */
    fun referencedHashes(): Set<String> =
        db.read {
            ServerLibraryChapterThumbnailsTable
                .select(ServerLibraryChapterThumbnailsTable.sha256)
                .mapTo(mutableSetOf()) { it[ServerLibraryChapterThumbnailsTable.sha256] }
        }

    /**
     * Replaces the chapter's thumbnail only while the entry exists with the expected binding revision and its
     * durable chapter still lists [sourceThumbnailUrl] as its thumbnail. The file is already in place.
     */
    fun replace(
        libraryId: String,
        chapterId: String,
        expectedBindingRevision: Long,
        sourceThumbnailUrl: String,
        sha256: String,
        contentType: String,
        bytes: Long,
        storedAt: Long,
    ): StoredChapterThumbnail? =
        db.write {
            val entry =
                ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.libraryId eq libraryId }.singleOrNull()
                    ?: return@write null
            if (entry[ServerLibraryEntriesTable.bindingRevision] != expectedBindingRevision) return@write null
            val listed =
                ServerLibraryChaptersTable
                    .selectAll()
                    .where { (ServerLibraryChaptersTable.libraryId eq libraryId) and (ServerLibraryChaptersTable.chapterId eq chapterId) }
                    .singleOrNull()
                    ?: return@write null
            if (CatalogJson.chapter(listed[ServerLibraryChaptersTable.chapterJson]).thumbnailUrl != sourceThumbnailUrl) return@write null
            val table = ServerLibraryChapterThumbnailsTable
            val current = row(libraryId, chapterId)
            if (current == null) {
                table.insert {
                    it[table.libraryId] = libraryId
                    it[table.chapterId] = chapterId
                    it[table.sha256] = sha256
                    it[table.contentType] = contentType
                    it[table.bytes] = bytes
                    it[table.sourceThumbnailUrl] = sourceThumbnailUrl
                    it[table.storedAt] = storedAt
                }
            } else {
                table.update({ table.id eq current[table.id] }) {
                    it[table.sha256] = sha256
                    it[table.contentType] = contentType
                    it[table.bytes] = bytes
                    it[table.sourceThumbnailUrl] = sourceThumbnailUrl
                    it[table.storedAt] = storedAt
                }
            }
            StoredChapterThumbnail(libraryId, chapterId, sha256, contentType, bytes, sourceThumbnailUrl, storedAt)
        }

    fun deleteAll() =
        db.write {
            ServerLibraryChapterThumbnailsTable.deleteAll()
            Unit
        }

    private fun row(
        libraryId: String,
        chapterId: String,
    ): ResultRow? =
        ServerLibraryChapterThumbnailsTable
            .selectAll()
            .where {
                (ServerLibraryChapterThumbnailsTable.libraryId eq libraryId) and
                    (ServerLibraryChapterThumbnailsTable.chapterId eq chapterId)
            }.singleOrNull()

    private fun domain(row: ResultRow) =
        StoredChapterThumbnail(
            row[ServerLibraryChapterThumbnailsTable.libraryId],
            row[ServerLibraryChapterThumbnailsTable.chapterId],
            row[ServerLibraryChapterThumbnailsTable.sha256],
            row[ServerLibraryChapterThumbnailsTable.contentType],
            row[ServerLibraryChapterThumbnailsTable.bytes],
            row[ServerLibraryChapterThumbnailsTable.sourceThumbnailUrl],
            row[ServerLibraryChapterThumbnailsTable.storedAt],
        )
}
