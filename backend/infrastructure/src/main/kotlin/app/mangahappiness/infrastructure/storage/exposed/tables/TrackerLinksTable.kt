package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull

/** The `tracker_links` table of the business schema. */
internal object TrackerLinksTable : Table("tracker_links") {
    val id = integer("id").autoIncrement()
    val publicId = text("public_id")
    val connectionId = integer("connection_id").references(TrackerConnectionsTable.id, onDelete = ReferenceOption.CASCADE)
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE).nullable()
    val sourceId = text("source_id").nullable()
    val mangaId = text("manga_id").nullable()
    val remoteId = text("remote_id")
    val remoteTitle = text("remote_title")
    val remoteUrl = text("remote_url").nullable()
    val remoteChapters = integer("remote_chapters").nullable()
    val remoteProgress = integer("remote_progress").nullable()
    val revision = long("revision")
    val lastSyncAt = long("last_sync_at").nullable()
    val lastError = text("last_error").nullable()
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(publicId)
        index("tracker_links_entry", false, libraryId)
        index("tracker_links_source", true, connectionId, sourceId, mangaId, filterCondition = { libraryId.isNull() })
        index("tracker_links_library", true, connectionId, libraryId, filterCondition = { libraryId.isNotNull() })
    }
}
