package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The latest recognized update of each chapter key. */
internal object ChapterUpdateItemsTable : Table("chapter_update_items") {
    val id = integer("id").autoIncrement()
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE)
    val chapterKey = text("chapter_key")
    val chapterId = text("chapter_id")
    val recordedAt = long("recorded_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(libraryId, chapterKey)
        index("chapter_update_items_work_date", false, libraryId, recordedAt, id)
    }
}
