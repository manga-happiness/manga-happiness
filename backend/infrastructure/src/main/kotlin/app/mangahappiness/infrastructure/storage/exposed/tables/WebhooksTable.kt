package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `webhooks` table of the business schema. */
internal object WebhooksTable : Table("webhooks") {
    val id = integer("id").autoIncrement()
    val webhookId = text("webhook_id")
    val userId = text("user_id").references(UsersTable.publicId, onDelete = ReferenceOption.CASCADE)
    val name = text("name")
    val enabled = integer("enabled")
    val method = text("method")
    val urlTemplate = text("url_template")
    val bodyTemplate = text("body_template").nullable()
    val createdAt = long("created_at")
    val updatedAt = long("updated_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(webhookId)
        index("webhooks_user", false, userId)
    }
}
