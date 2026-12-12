package app.mangahappiness.application.services

import app.mangahappiness.application.WebhookRenderer
import app.mangahappiness.application.WebhookSendFailure
import app.mangahappiness.application.WebhookSender
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.application.stores.WebhookStore
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.webhook.DeliveryState
import app.mangahappiness.domain.models.webhook.WebhookDelivery
import app.mangahappiness.domain.models.webhook.WebhookEvent
import app.mangahappiness.domain.models.webhook.WebhookRuleViolation
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Turns domain events into webhook deliveries and sends them outside the operations that produced
 * them. Each eligible webhook (enabled, owner enabled, event subscribed, work inside its category
 * rule) gets one delivery per event. Deliveries of a webhook leave in order; a failure is retried
 * up to [maxAttempts] times with growing waits, and a delivery left in flight by a stopped process
 * is resumed.
 */
class WebhookCoordinator(
    private val store: WebhookStore,
    private val renderer: WebhookRenderer,
    private val sender: WebhookSender,
    private val contexts: WebhookContexts,
    private val categories: CategoryStore,
    private val users: UserStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val maxAttempts: Int = 3,
    private val newId: () -> String = { "dl-" + UUID.randomUUID() },
    private val executor: ExecutorService = Executors.newFixedThreadPool(4) { Thread(it, "manga-webhooks").apply { isDaemon = true } },
) : AutoCloseable {
    private val sending = ConcurrentHashMap.newKeySet<String>()

    @Volatile private var closed = false

    init {
        store.resumeInFlight(now())
    }

    @Synchronized
    fun tick() {
        if (closed) return
        dispatch()
        send()
    }

    private fun dispatch() {
        val events = store.pendingEvents(100)
        if (events.isEmpty()) return
        val hooks = store.all().filter { it.enabled }
        val owners = users.users().associateBy { it.id }
        for (event in events) {
            val built = runCatching { contexts.of(event) }.getOrNull()
            if (built != null) {
                val (context, libraryId) = built
                val kind = WebhookEvent.fromWire(event.kind)
                val personal = kind == WebhookEvent.DOWNLOAD_COMPLETED_IN_MY_LIBRARY
                val workCategories = libraryId?.takeUnless { personal }?.let(categories::categoriesOf)
                val eligible = (event.payload["eligibleWebhooks"] as? List<*>)?.filterIsInstance<String>()?.toSet().orEmpty()
                for (hook in hooks) {
                    val owner = owners[hook.ownerId] ?: continue
                    if (owner.disabled || kind !in hook.events) continue
                    if (personal && hook.id !in eligible) continue
                    if (workCategories != null && !categories.rule(CategoryUse.webhook(hook.id)).admits(workCategories)) continue
                    val id = newId()
                    store.enqueue(
                        WebhookDelivery(
                            id,
                            hook.id,
                            event.id,
                            kind.wire,
                            context + mapOf("owner" to mapOf("username" to owner.username.value), "delivery" to mapOf("id" to id)),
                            false,
                            DeliveryState.PENDING,
                            0,
                            now(),
                            null,
                            null,
                            now(),
                            now(),
                        ),
                    )
                }
            }
            store.dispatched(event.id)
        }
    }

    private fun send() {
        for (delivery in store.due(now())) {
            if (!sending.add(delivery.webhookId)) continue
            val attempt =
                delivery.copy(
                    state = DeliveryState.IN_FLIGHT,
                    attempts = delivery.attempts + 1,
                    nextAttemptAt = now() + LEASE,
                    updatedAt = now(),
                )
            store.update(attempt)
            executor.submit {
                try {
                    store.update(deliver(attempt))
                    store.prune(attempt.webhookId, WebhookService.HISTORY)
                } finally {
                    sending.remove(attempt.webhookId)
                }
            }
        }
    }

    private fun deliver(attempt: WebhookDelivery): WebhookDelivery {
        val webhook = store.webhook(attempt.webhookId) ?: return attempt.copy(state = DeliveryState.FAILED, errorCode = "WEBHOOK_NOT_FOUND")
        val outcome =
            try {
                val status = sender.send(renderer.render(webhook, attempt.context))
                if (status in
                    200..299
                ) {
                    return attempt.copy(state = DeliveryState.SENT, httpStatus = status, errorCode = null, updatedAt = now())
                }
                attempt.copy(httpStatus = status, errorCode = WebhookSendFailure.HTTP_STATUS)
            } catch (failure: WebhookSendFailure) {
                attempt.copy(httpStatus = null, errorCode = failure.code)
            } catch (failure: WebhookRuleViolation) {
                return attempt.copy(state = DeliveryState.FAILED, errorCode = failure.code, updatedAt = now())
            }
        val exhausted = attempt.attempts >= maxAttempts
        return outcome.copy(
            state = if (exhausted) DeliveryState.FAILED else DeliveryState.PENDING,
            nextAttemptAt = now() + (BACKOFF shl attempt.attempts),
            updatedAt = now(),
        )
    }

    @Synchronized
    override fun close() {
        closed = true
        executor.shutdown()
        executor.awaitTermination(20, TimeUnit.SECONDS)
    }

    private companion object {
        /** A delivery in flight longer than this is resumed after a restart. */
        const val LEASE = 30_000L
        const val BACKOFF = 1_000L
    }
}
