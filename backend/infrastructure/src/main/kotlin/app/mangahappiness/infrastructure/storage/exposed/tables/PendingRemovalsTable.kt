package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `pending_removals` table of the business schema. */
internal object PendingRemovalsTable : Table("pending_removals") {
    val id = integer("id").autoIncrement()
    val userId = text("user_id").references(UsersTable.publicId, onDelete = ReferenceOption.CASCADE)
    val sourceId = text("source_id")
    val mangaId = text("manga_id")
    val chapterId = text("chapter_id")
    val createdAt = long("created_at")
    val touchedAt = long("touched_at")
    val chapterKey = text("chapter_key").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(userId, sourceId, mangaId, chapterId)
        index("pending_removals_key", false, chapterKey)
    }
}
