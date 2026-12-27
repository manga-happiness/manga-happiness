package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `user_sessions` table of the business schema. */
internal object UserSessionsTable : Table("user_sessions") {
    val id = integer("id").autoIncrement()
    val publicId = text("public_id")
    val tokenHash = text("token_hash")
    val userId = integer("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val createdAt = long("created_at")
    val lastUsedAt = long("last_used_at")
    val expiresAt = long("expires_at")
    val absoluteExpiresAt = long("absolute_expires_at")
    val userAgent = text("client_agent").nullable()
    val clientAddress = text("client_address").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(publicId)
        uniqueIndex(tokenHash)
        index("user_sessions_user", false, userId)
    }
}
