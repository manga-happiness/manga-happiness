package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.models.DomainEvent
import app.mangahappiness.application.stores.WebhookStore
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.webhook.DeliveryState
import app.mangahappiness.domain.models.webhook.Webhook
import app.mangahappiness.domain.models.webhook.WebhookDelivery
import app.mangahappiness.domain.models.webhook.WebhookEvent
import app.mangahappiness.domain.models.webhook.WebhookHeader
import app.mangahappiness.domain.models.webhook.WebhookMethod
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.security.SecretCipher
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.DomainEventsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerCategoryRulesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WebhookDeliveriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WebhookEventsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WebhookHeadersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WebhooksTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

/**
 * Webhooks with their header values encrypted in business SQLite (bound to the webhook and position),
 * their deliveries and the domain event outbox. Contexts are stored as JSON without header values.
 */
internal class WebhookPersistenceAdapter(
    private val db: BusinessDatabase,
    private val cipher: SecretCipher,
) : WebhookStore {
    override fun webhooks(ownerId: String): List<Webhook> =
        db.read {
            WebhooksTable
                .selectAll()
                .where { WebhooksTable.userId eq ownerId }
                .orderBy(WebhooksTable.id to SortOrder.ASC)
                .map(::domain)
        }

    override fun all(): List<Webhook> = db.read { WebhooksTable.selectAll().orderBy(WebhooksTable.id to SortOrder.ASC).map(::domain) }

    override fun webhook(id: String): Webhook? = db.read { webhookRow(id)?.let(::domain) }

    override fun save(webhook: Webhook): Webhook =
        db.write {
            val existing = webhookRow(webhook.id)
            if (existing == null) {
                WebhooksTable.insert {
                    it[webhookId] = webhook.id
                    it[userId] = webhook.ownerId
                    it[name] = webhook.name
                    it[enabled] = webhook.enabled.bit()
                    it[method] = webhook.method.name
                    it[urlTemplate] = webhook.url
                    it[bodyTemplate] = webhook.body
                    it[createdAt] = webhook.createdAt
                    it[updatedAt] = webhook.updatedAt
                }
            } else {
                WebhooksTable.update({ WebhooksTable.id eq existing[WebhooksTable.id] }) {
                    it[name] = webhook.name
                    it[enabled] = webhook.enabled.bit()
                    it[method] = webhook.method.name
                    it[urlTemplate] = webhook.url
                    it[bodyTemplate] = webhook.body
                    it[updatedAt] = webhook.updatedAt
                }
            }
            WebhookHeadersTable.deleteWhere { WebhookHeadersTable.webhookId eq webhook.id }
            WebhookHeadersTable.batchInsert(webhook.headers.withIndex(), shouldReturnGeneratedValues = false) { (position, header) ->
                this[WebhookHeadersTable.webhookId] = webhook.id
                this[WebhookHeadersTable.position] = position
                this[WebhookHeadersTable.name] = header.name
                this[WebhookHeadersTable.valueSecret] = cipher.encrypt(header.value, context(webhook.id, position))
            }
            WebhookEventsTable.deleteWhere { WebhookEventsTable.webhookId eq webhook.id }
            WebhookEventsTable.batchInsert(webhook.events, shouldReturnGeneratedValues = false) { event ->
                this[WebhookEventsTable.webhookId] = webhook.id
                this[WebhookEventsTable.kind] = event.wire
            }
            domain(checkNotNull(webhookRow(webhook.id)))
        }

    override fun delete(id: String) =
        db.write {
            val row = webhookRow(id) ?: return@write
            val key = row[WebhooksTable.id]
            val ruleKey = CategoryUse.webhook(id)
            ServerCategoryRulesTable.deleteWhere { ServerCategoryRulesTable.ruleKey eq ruleKey }
            WebhookDeliveriesTable.deleteWhere { WebhookDeliveriesTable.webhookId eq id }
            WebhookHeadersTable.deleteWhere { WebhookHeadersTable.webhookId eq id }
            WebhookEventsTable.deleteWhere { WebhookEventsTable.webhookId eq id }
            WebhooksTable.deleteWhere { WebhooksTable.id eq key }
            Unit
        }

    override fun enqueue(delivery: WebhookDelivery): Boolean =
        db.write {
            val event = delivery.eventId
            if (event != null) {
                val duplicate =
                    WebhookDeliveriesTable
                        .selectAll()
                        .where { (WebhookDeliveriesTable.webhookId eq delivery.webhookId) and (WebhookDeliveriesTable.eventId eq event) }
                        .any()
                if (duplicate) return@write false
            }
            if (webhookRow(delivery.webhookId) == null) return@write false
            WebhookDeliveriesTable.insert { fill(it, delivery) }
            true
        }

    override fun delivery(id: String): WebhookDelivery? = db.read { deliveryRow(id)?.let(::delivery) }

    override fun deliveries(
        webhookId: String,
        limit: Int,
    ): List<WebhookDelivery> = db.read { newestFirst(webhookId).take(limit).map(::delivery) }

    override fun due(now: Long): List<WebhookDelivery> =
        db.read {
            WebhookDeliveriesTable
                .selectAll()
                .where { WebhookDeliveriesTable.state inList listOf(DeliveryState.PENDING.name, DeliveryState.IN_FLIGHT.name) }
                .orderBy(WebhookDeliveriesTable.createdAt to SortOrder.ASC, WebhookDeliveriesTable.id to SortOrder.ASC)
                .toList()
                .groupBy { it[WebhookDeliveriesTable.webhookId] }
                .values
                .mapNotNull { unfinished ->
                    unfinished.first().takeIf {
                        it[WebhookDeliveriesTable.state] == DeliveryState.PENDING.name && it[WebhookDeliveriesTable.nextAttemptAt] <= now
                    }
                }.map(::delivery)
        }

    override fun update(delivery: WebhookDelivery) =
        db.write {
            val row = deliveryRow(delivery.id) ?: return@write
            WebhookDeliveriesTable.update({ WebhookDeliveriesTable.id eq row[WebhookDeliveriesTable.id] }) { fill(it, delivery) }
            Unit
        }

    override fun resumeInFlight(now: Long): Int =
        db.write {
            val ids =
                WebhookDeliveriesTable
                    .selectAll()
                    .where { WebhookDeliveriesTable.state eq DeliveryState.IN_FLIGHT.name }
                    .map { it[WebhookDeliveriesTable.id] }
            ids.chunked(CHUNK).forEach { chunk ->
                WebhookDeliveriesTable.update({ WebhookDeliveriesTable.id inList chunk }) {
                    it[state] = DeliveryState.PENDING.name
                    it[nextAttemptAt] = now
                    it[updatedAt] = now
                }
            }
            ids.size
        }

    override fun prune(
        webhookId: String,
        keep: Int,
    ) = db.write {
        val finished =
            newestFirst(webhookId).filter {
                it[WebhookDeliveriesTable.state] == DeliveryState.SENT.name || it[WebhookDeliveriesTable.state] == DeliveryState.FAILED.name
            }
        if (finished.size <= keep) return@write
        finished.drop(keep).map { it[WebhookDeliveriesTable.id] }.chunked(CHUNK).forEach { chunk ->
            WebhookDeliveriesTable.deleteWhere { WebhookDeliveriesTable.id inList chunk }
        }
    }

    override fun pendingEvents(limit: Int): List<DomainEvent> =
        db.read {
            DomainEventsTable
                .selectAll()
                .where { DomainEventsTable.dispatched eq 0 }
                .orderBy(DomainEventsTable.id to SortOrder.ASC)
                .limit(PENDING_BATCH)
                .toList()
                .take(limit)
                .map {
                    DomainEvent(
                        it[DomainEventsTable.eventId],
                        it[DomainEventsTable.kind],
                        it[DomainEventsTable.subjectKey],
                        it[DomainEventsTable.libraryId],
                        map(it[DomainEventsTable.payloadJson]),
                        it[DomainEventsTable.createdAt],
                    )
                }
        }

    override fun dispatched(eventId: String) =
        db.write {
            DomainEventsTable.update({ DomainEventsTable.eventId eq eventId }) { it[DomainEventsTable.dispatched] = 1 }
            Unit
        }

    private fun webhookRow(id: String): ResultRow? = WebhooksTable.selectAll().where { WebhooksTable.webhookId eq id }.singleOrNull()

    private fun deliveryRow(id: String): ResultRow? =
        WebhookDeliveriesTable.selectAll().where { WebhookDeliveriesTable.deliveryId eq id }.singleOrNull()

    private fun newestFirst(webhookId: String): List<ResultRow> =
        WebhookDeliveriesTable
            .selectAll()
            .where { WebhookDeliveriesTable.webhookId eq webhookId }
            .orderBy(WebhookDeliveriesTable.createdAt to SortOrder.DESC, WebhookDeliveriesTable.id to SortOrder.DESC)
            .toList()

    private fun domain(row: ResultRow): Webhook {
        val id = row[WebhooksTable.webhookId]
        return Webhook(
            id,
            row[WebhooksTable.userId],
            row[WebhooksTable.name],
            row[WebhooksTable.enabled] == 1,
            WebhookMethod.valueOf(row[WebhooksTable.method]),
            row[WebhooksTable.urlTemplate],
            WebhookHeadersTable
                .selectAll()
                .where { WebhookHeadersTable.webhookId eq id }
                .orderBy(WebhookHeadersTable.position to SortOrder.ASC)
                .map {
                    WebhookHeader(
                        it[WebhookHeadersTable.name],
                        cipher.decrypt(it[WebhookHeadersTable.valueSecret], context(id, it[WebhookHeadersTable.position])),
                    )
                },
            row[WebhooksTable.bodyTemplate],
            WebhookEventsTable
                .selectAll()
                .where { WebhookEventsTable.webhookId eq id }
                .orderBy(WebhookEventsTable.id to SortOrder.ASC)
                .mapTo(mutableSetOf()) { WebhookEvent.fromWire(it[WebhookEventsTable.kind]) },
            row[WebhooksTable.createdAt],
            row[WebhooksTable.updatedAt],
        )
    }

    private fun delivery(row: ResultRow) =
        WebhookDelivery(
            row[WebhookDeliveriesTable.deliveryId],
            row[WebhookDeliveriesTable.webhookId],
            row[WebhookDeliveriesTable.eventId],
            row[WebhookDeliveriesTable.kind],
            map(row[WebhookDeliveriesTable.contextJson]),
            row[WebhookDeliveriesTable.test] == 1,
            DeliveryState.valueOf(row[WebhookDeliveriesTable.state]),
            row[WebhookDeliveriesTable.attempts],
            row[WebhookDeliveriesTable.nextAttemptAt],
            row[WebhookDeliveriesTable.httpStatus],
            row[WebhookDeliveriesTable.errorCode],
            row[WebhookDeliveriesTable.createdAt],
            row[WebhookDeliveriesTable.updatedAt],
        )

    /** Every column of a delivery row, as a whole-row save writes it. */
    private fun fill(
        statement: UpdateBuilder<*>,
        value: WebhookDelivery,
    ) {
        statement[WebhookDeliveriesTable.deliveryId] = value.id
        statement[WebhookDeliveriesTable.webhookId] = value.webhookId
        statement[WebhookDeliveriesTable.eventId] = value.eventId
        statement[WebhookDeliveriesTable.kind] = value.kind
        statement[WebhookDeliveriesTable.contextJson] = JsonValues.encode(value.context)
        statement[WebhookDeliveriesTable.test] = value.test.bit()
        statement[WebhookDeliveriesTable.state] = value.state.name
        statement[WebhookDeliveriesTable.attempts] = value.attempts
        statement[WebhookDeliveriesTable.nextAttemptAt] = value.nextAttemptAt
        statement[WebhookDeliveriesTable.httpStatus] = value.httpStatus
        statement[WebhookDeliveriesTable.errorCode] = value.errorCode
        statement[WebhookDeliveriesTable.createdAt] = value.createdAt
        statement[WebhookDeliveriesTable.updatedAt] = value.updatedAt
    }

    @Suppress("UNCHECKED_CAST")
    private fun map(text: String): Map<String, Any?> = narrow(JsonValues.plain(JsonValues.parse(text))) as Map<String, Any?>

    /** Plain values as stored contexts always read back: integers that fit an `Int` are `Int`, others `Long`. */
    private fun narrow(value: Any?): Any? =
        when (value) {
            is Long -> if (value in Int.MIN_VALUE..Int.MAX_VALUE) value.toInt() else value
            is Map<*, *> -> value.mapValues { (_, item) -> narrow(item) }
            is List<*> -> value.map(::narrow)
            else -> value
        }

    private fun context(
        webhookId: String,
        position: Int,
    ) = "webhook-header:$webhookId:$position"

    private companion object {
        const val CHUNK = 500
        const val PENDING_BATCH = 100
    }
}
