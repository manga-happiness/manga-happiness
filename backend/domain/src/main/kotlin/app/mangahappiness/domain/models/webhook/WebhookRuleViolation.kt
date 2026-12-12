package app.mangahappiness.domain.models.webhook

/** A webhook broke a rule; [code] is a stable public code, [detail] names the offending part. */
class WebhookRuleViolation(
    val code: String,
    val detail: String? = null,
) : RuntimeException("Webhook rule: $code") {
    companion object {
        const val INVALID_NAME = "WEBHOOK_INVALID_NAME"
        const val INVALID_URL = "WEBHOOK_INVALID_URL"
        const val INVALID_HEADER = "WEBHOOK_INVALID_HEADER"
        const val RESTRICTED_HEADER = "WEBHOOK_RESTRICTED_HEADER"
        const val INVALID_TEMPLATE = "WEBHOOK_INVALID_TEMPLATE"
        const val INVALID_EVENT = "WEBHOOK_INVALID_EVENT"
        const val TOO_LARGE = "WEBHOOK_TOO_LARGE"
    }
}
