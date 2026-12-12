package app.mangahappiness.application.services

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.WebhookRenderer
import app.mangahappiness.application.WebhookSendFailure
import app.mangahappiness.application.WebhookSender
import app.mangahappiness.application.models.RenderedRequest
import app.mangahappiness.application.models.WebhookDraft
import app.mangahappiness.application.models.WebhookOverview
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.application.stores.WebhookStore
import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.webhook.DeliveryState
import app.mangahappiness.domain.models.webhook.Webhook
import app.mangahappiness.domain.models.webhook.WebhookDelivery
import app.mangahappiness.domain.models.webhook.WebhookEvent
import java.util.UUID

/**
 * The webhooks of each user. Every operation is owned by the signed-in user: another user's
 * webhook answers `WEBHOOK_NOT_FOUND`. Saving renders the webhook with sample data of every
 * subscribed event and refuses invalid templates and URLs. Administrators only see [overview].
 */
class WebhookService(
    private val store: WebhookStore,
    private val renderer: WebhookRenderer,
    private val sender: WebhookSender,
    private val contexts: WebhookContexts,
    private val categories: CategoryStore,
    private val users: UserStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { "wh-" + UUID.randomUUID() },
) {
    fun list(ownerId: String): List<Webhook> = store.webhooks(ownerId).sortedBy { it.name.lowercase() }

    fun get(
        ownerId: String,
        id: String,
    ): Webhook = store.webhook(id)?.takeIf { it.ownerId == ownerId } ?: throw AutomationFailure(AutomationFailure.WEBHOOK_NOT_FOUND)

    fun rule(webhookId: String): CategoryRule = categories.rule(CategoryUse.webhook(webhookId))

    fun create(
        ownerId: String,
        draft: WebhookDraft,
    ): Webhook {
        val time = now()
        return save(
            Webhook(
                newId(),
                ownerId,
                draft.name.trim(),
                draft.enabled,
                draft.method,
                draft.url.trim(),
                draft.headers,
                draft.body,
                draft.events,
                time,
                time,
            ),
            draft.rule,
        )
    }

    fun update(
        ownerId: String,
        id: String,
        draft: WebhookDraft,
    ): Webhook {
        val current = get(ownerId, id)
        return save(
            current.copy(
                name = draft.name.trim(),
                enabled = draft.enabled,
                method = draft.method,
                url = draft.url.trim(),
                headers = draft.headers,
                body = draft.body,
                events = draft.events,
                updatedAt = now(),
            ),
            draft.rule,
        )
    }

    fun delete(
        ownerId: String,
        id: String,
    ) {
        get(ownerId, id)
        store.delete(id)
    }

    /** The request [draft] would send for [event], with sample data, without sending it. */
    fun preview(
        ownerId: String,
        draft: WebhookDraft,
        event: WebhookEvent,
    ): RenderedRequest {
        val time = now()
        val webhook =
            Webhook(
                "preview",
                ownerId,
                draft.name.ifBlank {
                    "preview"
                },
                draft.enabled,
                draft.method,
                draft.url.trim(),
                draft.headers,
                draft.body,
                draft.events,
                time,
                time,
            )
        return renderer.render(webhook, sample(ownerId, event))
    }

    /** Sends one real request with sample data of [event] and records it as a test. */
    fun test(
        ownerId: String,
        id: String,
        event: WebhookEvent,
    ): WebhookDelivery {
        val webhook = get(ownerId, id)
        val context = sample(ownerId, event)
        val time = now()
        val pending =
            WebhookDelivery(newId(), webhook.id, null, event.wire, context, true, DeliveryState.IN_FLIGHT, 1, time, null, null, time, time)
        store.enqueue(pending)
        val finished =
            try {
                val status = sender.send(renderer.render(webhook, context + ("delivery" to mapOf("id" to pending.id))))
                if (status in 200..299) {
                    pending.copy(state = DeliveryState.SENT, httpStatus = status)
                } else {
                    pending.copy(state = DeliveryState.FAILED, httpStatus = status, errorCode = WebhookSendFailure.HTTP_STATUS)
                }
            } catch (failure: WebhookSendFailure) {
                pending.copy(state = DeliveryState.FAILED, errorCode = failure.code)
            }
        store.update(finished.copy(updatedAt = now()))
        store.prune(webhook.id, HISTORY)
        return finished
    }

    fun deliveries(
        ownerId: String,
        id: String,
    ): List<WebhookDelivery> = store.deliveries(get(ownerId, id).id, HISTORY)

    /** Sends a recorded delivery again, as a new delivery with the same event content. */
    fun resend(
        ownerId: String,
        id: String,
        deliveryId: String,
    ): WebhookDelivery {
        val webhook = get(ownerId, id)
        val original =
            store.delivery(deliveryId)?.takeIf { it.webhookId == webhook.id }
                ?: throw AutomationFailure(AutomationFailure.DELIVERY_NOT_FOUND)
        val time = now()
        val copy =
            original.copy(
                id = newId(),
                eventId = null,
                state = DeliveryState.PENDING,
                attempts = 0,
                nextAttemptAt = time,
                httpStatus = null,
                errorCode = null,
                createdAt = time,
                updatedAt = time,
            )
        store.enqueue(copy)
        return copy
    }

    /** Every user's webhooks for administrators, without header values. */
    fun overview(): List<WebhookOverview> {
        val names = users.users().associate { it.id to it.username.value }
        return store
            .all()
            .map { webhook ->
                val last = store.deliveries(webhook.id, 1).firstOrNull()
                WebhookOverview(
                    webhook.copy(
                        headers =
                            webhook.headers.map {
                                it.copy(value = "")
                            },
                    ),
                    names[webhook.ownerId].orEmpty(),
                    last?.state,
                    last?.updatedAt,
                )
            }.sortedWith(compareBy({ it.ownerName.lowercase() }, { it.webhook.name.lowercase() }))
    }

    private fun save(
        webhook: Webhook,
        rule: CategoryRule,
    ): Webhook {
        val events = webhook.events.ifEmpty { WebhookEvent.entries.toSet() }
        events.forEach { renderer.render(webhook, sample(webhook.ownerId, it)) }
        val saved = store.save(webhook)
        categories.saveRule(CategoryUse.webhook(saved.id), rule)
        return saved
    }

    private fun sample(
        ownerId: String,
        event: WebhookEvent,
    ): Map<String, Any?> =
        contexts.sample(event) +
            mapOf(
                "owner" to mapOf("username" to users.user(ownerId)?.username?.value),
                "delivery" to mapOf("id" to "delivery-sample"),
            )

    companion object {
        const val HISTORY = 100
    }
}
