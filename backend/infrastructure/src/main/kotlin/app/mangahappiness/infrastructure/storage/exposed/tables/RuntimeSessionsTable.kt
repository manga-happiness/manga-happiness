package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `runtime_sessions` table of the business schema. */
internal object RuntimeSessionsTable : Table("runtime_sessions") {
    val id = integer("id").autoIncrement()
    val externalId = text("external_id")
    val sourceId = text("source_id")
    val generation = long("generation")
    val revision = long("revision")
    val status = text("status")
    val sourceRevision = text("source_revision").nullable()
    val ownUserAgent = integer("own_identity")
    val userAgentOrigin = text("identity_origin").nullable()
    val deliverySolver = text("delivery_solver").nullable()
    val deliveryUntil = long("delivery_until").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(externalId)
    }
}
