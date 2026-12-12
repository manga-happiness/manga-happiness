package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.isNotNull

/** The `webhook_deliveries` table of the business schema. */
internal object WebhookDeliveriesTable : Table("webhook_deliveries") {
    val id = integer("id").autoIncrement()
    val deliveryId = text("delivery_id")
    val webhookId = text("webhook_id").references(WebhooksTable.webhookId, onDelete = ReferenceOption.CASCADE)
    val eventId = text("event_id").nullable()
    val kind = text("kind")
    val contextJson = text("context_json")
    val test = integer("test")
    val state = text("state")
    val attempts = integer("attempts")
    val nextAttemptAt = long("next_attempt_at")
    val httpStatus = integer("http_status").nullable()
    val errorCode = text("error_code").nullable()
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(deliveryId)
        index("webhook_deliveries_due", false, state, nextAttemptAt)
        index("webhook_deliveries_event", true, webhookId, eventId, filterCondition = { eventId.isNotNull() })
    }
}
