package app.mangahappiness.domain.models.webhook

/**
 * A webhook of one user: an HTTP request built from templates ([url], header values, [body])
 * for each subscribed event. A null [body] sends no body.
 */
data class Webhook(
    val id: String,
    val ownerId: String,
    val name: String,
    val enabled: Boolean,
    val method: WebhookMethod,
    val url: String,
    val headers: List<WebhookHeader>,
    val body: String?,
    val events: Set<WebhookEvent>,
    val createdAt: Long,
    val updatedAt: Long,
) {
    init {
        if (name.isBlank() || name.trim().length > MAX_NAME || name.any { it.isISOControl() }) {
            throw WebhookRuleViolation(WebhookRuleViolation.INVALID_NAME)
        }
        if (url.isBlank() || url.length > MAX_URL) throw WebhookRuleViolation(WebhookRuleViolation.INVALID_URL)
        if (headers.size > MAX_HEADERS) throw WebhookRuleViolation(WebhookRuleViolation.TOO_LARGE)
        if ((body?.length ?: 0) > MAX_BODY) throw WebhookRuleViolation(WebhookRuleViolation.TOO_LARGE)
    }

    override fun toString(): String = "Webhook($id, $name)"

    companion object {
        const val MAX_NAME = 100
        const val MAX_URL = 4096
        const val MAX_HEADERS = 32
        const val MAX_BODY = 65536
    }
}
