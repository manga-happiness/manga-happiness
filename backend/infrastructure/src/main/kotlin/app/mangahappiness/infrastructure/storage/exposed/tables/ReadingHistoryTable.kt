package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

internal object ReadingHistoryTable : Table("reading_history") {
    val id = integer("id").autoIncrement()
    val userId = integer("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE)
    val sourceId = text("source_id")
    val mangaId = text("manga_id")
    val chapterId = text("chapter_id")
    val chapterName = text("chapter_name").nullable()
    val chapterNumber = text("chapter_number").nullable()
    val readAt = long("read_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(userId, libraryId)
        index("reading_history_page", false, userId, readAt, id)
    }
}
