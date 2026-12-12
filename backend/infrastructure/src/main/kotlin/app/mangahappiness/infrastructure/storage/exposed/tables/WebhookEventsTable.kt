package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `webhook_events` table of the business schema. */
internal object WebhookEventsTable : Table("webhook_events") {
    val id = integer("id").autoIncrement()
    val webhookId = text("webhook_id").references(WebhooksTable.webhookId, onDelete = ReferenceOption.CASCADE)
    val kind = text("kind")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(webhookId, kind)
    }
}
