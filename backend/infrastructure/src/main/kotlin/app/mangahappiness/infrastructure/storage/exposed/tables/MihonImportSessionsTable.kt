package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `mihon_import_sessions` table of the business schema. */
internal object MihonImportSessionsTable : Table("mihon_import_sessions") {
    val id = integer("id").autoIncrement()
    val publicId = text("public_id")
    val ownerId = text("owner_id").references(UsersTable.publicId, onDelete = ReferenceOption.CASCADE)
    val kind = text("kind")
    val state = text("state")
    val ignored = text("ignored")
    val sources = text("sources")
    val revision = long("revision")
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")
    val expiresAt = long("expires_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(publicId)
        index("mihon_import_sessions_owner", false, ownerId, kind, createdAt)
    }
}
