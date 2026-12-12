package app.mangahappiness.application

import app.mangahappiness.application.models.RenderedRequest
import app.mangahappiness.domain.models.webhook.Webhook

/** Renders the templates of a webhook over an event context. */
interface WebhookRenderer {
    /**
     * The request for [context]; a template that cannot be parsed fails with `WEBHOOK_INVALID_TEMPLATE`
     * and a rendered URL that is not `http`/`https` with a host, or carries credentials, with
     * `WEBHOOK_INVALID_URL` (both [app.mangahappiness.domain.models.webhook.WebhookRuleViolation]).
     */
    fun render(
        webhook: Webhook,
        context: Map<String, Any?>,
    ): RenderedRequest
}
