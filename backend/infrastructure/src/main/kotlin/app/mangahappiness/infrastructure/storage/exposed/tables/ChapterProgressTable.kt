package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `chapter_progress` table of the business schema. */
internal object ChapterProgressTable : Table("chapter_progress") {
    val id = integer("id").autoIncrement()
    val userId = integer("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val sourceId = text("source_id")
    val mangaId = text("manga_id")
    val chapterId = text("chapter_id")
    val state = text("state")
    val sourcePage = integer("source_page").nullable()
    val part = integer("part").nullable()
    val imageIndex = integer("image_index").nullable()
    val revision = long("revision")
    val updatedAt = long("updated_at")
    val chapterKey = text("chapter_key").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        index("chapter_progress_key", false, chapterKey)
        index("chapter_progress_work", false, sourceId, mangaId)
        index("chapter_progress_chapter", true, userId, sourceId, mangaId, chapterId)
    }
}
