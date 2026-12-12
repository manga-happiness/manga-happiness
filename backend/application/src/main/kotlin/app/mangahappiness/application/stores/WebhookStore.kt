package app.mangahappiness.application.stores

import app.mangahappiness.application.models.DomainEvent
import app.mangahappiness.domain.models.webhook.Webhook
import app.mangahappiness.domain.models.webhook.WebhookDelivery

/** Webhooks with their decrypted header values, their deliveries and the domain event outbox. */
interface WebhookStore {
    fun webhooks(ownerId: String): List<Webhook>

    fun all(): List<Webhook>

    fun webhook(id: String): Webhook?

    /** Inserts or replaces the webhook, its encrypted headers and its events. */
    fun save(webhook: Webhook): Webhook

    /** Removes the webhook, its deliveries and its category rule. */
    fun delete(id: String)

    /** Records a delivery unless the webhook already has one for [WebhookDelivery.eventId]. */
    fun enqueue(delivery: WebhookDelivery): Boolean

    fun delivery(id: String): WebhookDelivery?

    /** The most recent deliveries of a webhook, newest first. */
    fun deliveries(
        webhookId: String,
        limit: Int,
    ): List<WebhookDelivery>

    /**
     * For each webhook, its oldest unfinished delivery when it is pending and due at [now]; a
     * webhook with a delivery in flight has none, so deliveries leave in order.
     */
    fun due(now: Long): List<WebhookDelivery>

    fun update(delivery: WebhookDelivery)

    /** Deliveries left in flight by a stopped process become pending again. */
    fun resumeInFlight(now: Long): Int

    /** Keeps the [keep] most recent finished deliveries of the webhook. */
    fun prune(
        webhookId: String,
        keep: Int,
    )

    /** Domain events not dispatched yet, oldest first. */
    fun pendingEvents(limit: Int): List<DomainEvent>

    fun dispatched(eventId: String)
}
