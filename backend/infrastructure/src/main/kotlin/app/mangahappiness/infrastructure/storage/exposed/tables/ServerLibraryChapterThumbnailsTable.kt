package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `server_library_chapter_thumbnails` table of the business schema. */
internal object ServerLibraryChapterThumbnailsTable : Table("server_library_chapter_thumbnails") {
    val id = integer("id").autoIncrement()
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE)
    val chapterId = text("chapter_id")
    val sha256 = text("sha256")
    val contentType = text("content_type")
    val bytes = long("bytes")
    val sourceThumbnailUrl = text("source_thumbnail_url")
    val storedAt = long("stored_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(libraryId, chapterId)
        index("server_library_chapter_thumbnails_sha256", false, sha256)
    }
}
