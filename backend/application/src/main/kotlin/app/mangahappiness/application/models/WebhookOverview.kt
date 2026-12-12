package app.mangahappiness.application.models

import app.mangahappiness.domain.models.webhook.DeliveryState
import app.mangahappiness.domain.models.webhook.Webhook

/** A webhook as administrators see it: never with header values. */
data class WebhookOverview(
    val webhook: Webhook,
    val ownerName: String,
    val lastState: DeliveryState?,
    val lastAt: Long?,
)
