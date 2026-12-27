package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `known_devices` table of the business schema. */
internal object KnownDevicesTable : Table("known_devices") {
    val id = integer("id").autoIncrement()
    val deviceHash = text("device_hash")
    val userId = integer("user_id").references(UsersTable.id, onDelete = ReferenceOption.CASCADE)
    val createdAt = long("created_at")
    val lastUsedAt = long("last_used_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(deviceHash, userId)
        index("known_devices_user", false, userId)
    }
}
