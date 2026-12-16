package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `server_library_chapters` table of the business schema. */
internal object ServerLibraryChaptersTable : Table("server_library_chapters") {
    val id = integer("id").autoIncrement()
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE)
    val chapterId = text("chapter_id")
    val chapterJson = text("chapter_json")
    val numberCanonical = text("number_canonical").nullable()
    val position = integer("position")
    val firstSeenAt = long("first_seen_at")
    val lastSeenAt = long("last_seen_at")
    val availableAtSource = integer("available_at_source")
    val supersededBy = text("superseded_by").nullable()
    val chapterKey = text("chapter_key").nullable()
    val releaseDate = text("release_date").nullable()
    val localChapter = integer("local_chapter")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(libraryId, chapterId)
        index("server_library_chapters_key", false, libraryId, chapterKey)
        index("server_library_chapters_number", false, libraryId, numberCanonical)
    }
}
