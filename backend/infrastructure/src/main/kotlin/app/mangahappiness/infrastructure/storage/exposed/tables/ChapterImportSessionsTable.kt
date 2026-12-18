package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `chapter_import_sessions` table of the business schema. */
internal object ChapterImportSessionsTable : Table("chapter_import_sessions") {
    val id = integer("id").autoIncrement()
    val publicId = text("public_id")
    val ownerId = text("owner_id").references(UsersTable.publicId, onDelete = ReferenceOption.CASCADE)
    val state = text("state")
    val replaceExisting = integer("replace_existing")
    val uploadedFiles = integer("uploaded_files")
    val uploadedBytes = long("uploaded_bytes")
    val revision = long("revision")
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
    val expiresAt = long("expires_at")
    val queuePosition = integer("queue_position").nullable()
    val queuedAt = long("queued_at").nullable()
    val finishedAt = long("finished_at").nullable()
    val attempt = long("attempt")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(publicId)
        index("chapter_import_sessions_owner", false, ownerId, state)
    }
}
