package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `interventions` table of the business schema. */
internal object InterventionsTable : Table("interventions") {
    val id = integer("id").autoIncrement()
    val externalId = text("external_id")
    val sessionId = text("session_id")
    val sourceId = text("source_id")
    val state = text("state")
    val reason = text("reason")
    val operationsJson = text("operations_json")
    val revision = long("revision")
    val updatedAt = long("updated_at")
    val browserAvailable = integer("browser_available")
    val sourceRevision = text("source_revision").nullable()
    val endReason = text("end_reason").nullable()
    val dismissed = integer("dismissed").default(0)

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(externalId)
    }
}
