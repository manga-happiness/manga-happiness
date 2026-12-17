package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `tracker_connections` table of the business schema. */
internal object TrackerConnectionsTable : Table("tracker_connections") {
    val id = integer("id").autoIncrement()
    val publicId = text("public_id")
    val userId = integer("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val provider = text("provider")
    val accountId = text("account_id")
    val accountName = text("account_name")
    val state = text("state")
    val sendOnRead = integer("send_on_read")
    val syncOnOpen = integer("sync_on_open")
    val librarySyncHours = integer("library_sync_hours")
    val librarySyncedAt = long("library_synced_at").nullable()
    val accessToken = text("access_token")
    val refreshToken = text("refresh_token").nullable()
    val expiresAt = long("expires_at").nullable()
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(publicId)
        index("tracker_connections_account", true, userId, provider, accountId)
    }
}
