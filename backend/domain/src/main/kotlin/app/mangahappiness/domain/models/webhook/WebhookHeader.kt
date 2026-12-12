package app.mangahappiness.domain.models.webhook

import java.util.Locale

/**
 * One header of a webhook; [value] is a template and a private value. The name is an HTTP token
 * that the HTTP client does not control itself.
 */
data class WebhookHeader(
    val name: String,
    val value: String,
) {
    init {
        if (!TOKEN.matches(name)) throw WebhookRuleViolation(WebhookRuleViolation.INVALID_HEADER, name)
        if (name.lowercase(Locale.ROOT) in RESTRICTED) throw WebhookRuleViolation(WebhookRuleViolation.RESTRICTED_HEADER, name)
        if (value.length > MAX_VALUE || value.any { it == '\r' || it == '\n' }) {
            throw WebhookRuleViolation(WebhookRuleViolation.INVALID_HEADER, name)
        }
    }

    override fun toString(): String = "WebhookHeader($name)"

    companion object {
        const val MAX_VALUE = 8192
        private val TOKEN = Regex("""[!#$%&'*+.^_`|~0-9A-Za-z-]{1,128}""")
        val RESTRICTED =
            setOf("connection", "content-length", "expect", "host", "upgrade", "transfer-encoding", "keep-alive", "te", "trailer")
    }
}
