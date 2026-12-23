package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `server_library_covers` table of the business schema. */
internal object ServerLibraryCoversTable : Table("server_library_covers") {
    val id = integer("id").autoIncrement()
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE)
    val sha256 = text("sha256")
    val contentType = text("content_type")
    val bytes = long("bytes")
    val sourceCoverUrl = text("source_cover_url").nullable()
    val storedAt = long("stored_at")

    /** A person uploaded it or kept it in a migration, so a change at the source never replaces it. */
    val chosen = bool("chosen")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(libraryId)
        index("server_library_covers_sha256", false, sha256)
    }
}
