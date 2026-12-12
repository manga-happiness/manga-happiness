package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `webhook_headers` table of the business schema. */
internal object WebhookHeadersTable : Table("webhook_headers") {
    val id = integer("id").autoIncrement()
    val webhookId = text("webhook_id").references(WebhooksTable.webhookId, onDelete = ReferenceOption.CASCADE)
    val position = integer("position")
    val name = text("name")
    val valueSecret = text("value_secret")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(webhookId, position)
    }
}
