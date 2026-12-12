package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `tracker_clients` table of the business schema. */
internal object TrackerClientsTable : Table("tracker_clients") {
    val id = integer("id").autoIncrement()
    val provider = text("provider")
    val clientId = text("client_id")
    val clientSecret = text("client_secret").nullable()
    val updatedAt = long("updated_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(provider)
    }
}
