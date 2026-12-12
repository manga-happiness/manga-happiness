package app.mangahappiness.domain.models.webhook

/**
 * One delivery of an event (or a test) to a webhook. [context] is the template context of the
 * event, without header values; [errorCode] is a typed public code of the last failure.
 */
data class WebhookDelivery(
    val id: String,
    val webhookId: String,
    val eventId: String?,
    val kind: String,
    val context: Map<String, Any?>,
    val test: Boolean,
    val state: DeliveryState,
    val attempts: Int,
    val nextAttemptAt: Long,
    val httpStatus: Int?,
    val errorCode: String?,
    val createdAt: Long,
    val updatedAt: Long,
)
