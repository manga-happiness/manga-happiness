package app.mangahappiness.application.models

import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.domain.models.webhook.WebhookEvent
import app.mangahappiness.domain.models.webhook.WebhookHeader
import app.mangahappiness.domain.models.webhook.WebhookMethod

/** A webhook as its owner writes it; [rule] limits the works its events may concern. */
data class WebhookDraft(
    val name: String,
    val enabled: Boolean,
    val method: WebhookMethod,
    val url: String,
    val headers: List<WebhookHeader>,
    val body: String?,
    val events: Set<WebhookEvent>,
    val rule: CategoryRule = CategoryRule.ALL,
) {
    override fun toString(): String = "WebhookDraft($name)"
}
