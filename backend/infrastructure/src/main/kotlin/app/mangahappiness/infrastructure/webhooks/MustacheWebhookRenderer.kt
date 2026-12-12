package app.mangahappiness.infrastructure.webhooks

import app.mangahappiness.application.WebhookRenderer
import app.mangahappiness.application.models.RenderedRequest
import app.mangahappiness.domain.models.webhook.Webhook
import app.mangahappiness.domain.models.webhook.WebhookHeader
import app.mangahappiness.domain.models.webhook.WebhookRuleViolation
import com.samskivert.mustache.BasicCollector
import com.samskivert.mustache.Escapers
import com.samskivert.mustache.Mustache
import com.samskivert.mustache.MustacheException
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Renders webhook templates with JMustache over map contexts only. Values inserted in the URL are
 * URL-encoded, header values are inserted as they are, and a body whose `Content-Type` is JSON
 * escapes its values for JSON. Missing values render empty and empty values make sections false.
 */
class MustacheWebhookRenderer : WebhookRenderer {
    private val url = compiler { URLEncoder.encode(it, StandardCharsets.UTF_8).replace("+", "%20") }
    private val plain = compiler(Escapers.NONE::escape)
    private val json = compiler(::jsonEscape)

    override fun render(
        webhook: Webhook,
        context: Map<String, Any?>,
    ): RenderedRequest {
        val address = execute(url, webhook.url, context).trim()
        val parsed = runCatching { URI(address) }.getOrNull()
        if (parsed == null || parsed.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https") || parsed.host.isNullOrBlank() ||
            parsed.rawUserInfo != null
        ) {
            throw WebhookRuleViolation(WebhookRuleViolation.INVALID_URL)
        }
        val headers =
            webhook.headers.map { header ->
                val value = execute(plain, header.value, context)
                if (value.any { it == '\r' || it == '\n' } || value.length > WebhookHeader.MAX_VALUE) {
                    throw WebhookRuleViolation(WebhookRuleViolation.INVALID_HEADER, header.name)
                }
                header.name to value
            }
        val isJson =
            headers.any { (name, value) -> name.equals("Content-Type", ignoreCase = true) && value.lowercase(Locale.ROOT).contains("json") }
        val body = webhook.body?.let { execute(if (isJson) json else plain, it, context) }
        return RenderedRequest(webhook.method.name, parsed.toASCIIString(), headers, body)
    }

    private fun execute(
        compiler: Mustache.Compiler,
        template: String,
        context: Map<String, Any?>,
    ): String =
        try {
            compiler.compile(template).execute(context)
        } catch (_: MustacheException) {
            throw WebhookRuleViolation(WebhookRuleViolation.INVALID_TEMPLATE)
        }

    private fun compiler(escape: (String) -> String): Mustache.Compiler =
        Mustache
            .compiler()
            .defaultValue("")
            .emptyStringIsFalse(true)
            .withCollector(MapCollector)
            .withEscaper(Mustache.Escaper { escape(it) })

    /** Resolves only map keys and list items, never methods or fields of objects. */
    private object MapCollector : BasicCollector() {
        override fun <K, V> createFetcherCache(): MutableMap<K, V> = ConcurrentHashMap()
    }

    companion object {
        /** Escapes text for a JSON string literal. */
        fun jsonEscape(text: String): String =
            buildString(text.length + 8) {
                for (char in text) {
                    when {
                        char == '"' -> append("\\\"")
                        char == '\\' -> append("\\\\")
                        char == '\n' -> append("\\n")
                        char == '\r' -> append("\\r")
                        char == '\t' -> append("\\t")
                        char < ' ' || char == ' ' || char == ' ' -> append(String.format(Locale.ROOT, "\\u%04x", char.code))
                        else -> append(char)
                    }
                }
            }
    }
}
