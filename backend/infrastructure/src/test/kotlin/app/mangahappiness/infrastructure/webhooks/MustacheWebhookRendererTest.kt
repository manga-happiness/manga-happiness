package app.mangahappiness.infrastructure.webhooks

import app.mangahappiness.domain.models.webhook.Webhook
import app.mangahappiness.domain.models.webhook.WebhookEvent
import app.mangahappiness.domain.models.webhook.WebhookHeader
import app.mangahappiness.domain.models.webhook.WebhookMethod
import app.mangahappiness.domain.models.webhook.WebhookRuleViolation
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.json.JsonValues.text
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class MustacheWebhookRendererTest {
    private val renderer = MustacheWebhookRenderer()
    private val context =
        mapOf(
            "event" to "chapters.discovered",
            "work" to mapOf("title" to "Ação \"Total\" & mais", "link" to "https://app.example/manga/x/lib-1"),
            "chapters" to listOf(mapOf("name" to "Capítulo 51"), mapOf("name" to "Capítulo 52")),
            "download" to mapOf("error" to null),
        )

    private fun webhook(
        url: String = "https://hooks.example/notify",
        body: String? = null,
        headers: List<WebhookHeader> = emptyList(),
    ) = Webhook("wh-1", "user", "Test", true, WebhookMethod.POST, url, headers, body, setOf(WebhookEvent.CHAPTERS_DISCOVERED), 1, 1)

    @Test
    fun `values in the URL are URL-encoded`() {
        val rendered = renderer.render(webhook(url = "https://ntfy.example/topic?title={{work.title}}"), context)
        assertEquals("https://ntfy.example/topic?title=A%C3%A7%C3%A3o%20%22Total%22%20%26%20mais", rendered.url)
    }

    @Test
    fun `a JSON body escapes values and stays valid JSON`() {
        val rendered =
            renderer.render(
                webhook(
                    body = """{"title":"{{work.title}}","chapters":[{{#chapters}}"{{name}}",{{/chapters}}"end"]}""",
                    headers = listOf(WebhookHeader("Content-Type", "application/json")),
                ),
                context,
            )
        val parsed = JsonValues.parse(checkNotNull(rendered.body)).jsonObject
        assertEquals("Ação \"Total\" & mais", parsed.text("title"))
        assertEquals(
            listOf("Capítulo 51", "Capítulo 52", "end"),
            parsed.getValue("chapters").jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun `the Home Assistant preset body renders valid JSON with escaped line breaks`() {
        // Same template as the frontend "homeAssistant" preset (webhooks.models.ts).
        val body =
            """{"event":"{{event}}",""" +
                """"title":"{{#work.title}}{{work.title}}{{/work.title}}{{^work.title}}Manga Happiness{{/work.title}}",""" +
                """"message":"{{#chapters}}{{name}}\n{{/chapters}}""" +
                """{{#download}}{{download.chapterName}}: {{download.status}}\n{{/download}}""" +
                """{{#intervention}}{{intervention.sourceId}}: {{intervention.reason}}{{/intervention}}",""" +
                """"link":"{{work.link}}{{intervention.link}}","count":"{{count}}","timestamp":"{{timestamp}}"}"""
        // A discovery context carries no download section.
        val rendered =
            renderer.render(
                webhook(body = body, headers = listOf(WebhookHeader("Content-Type", "application/json"))),
                context - "download",
            )
        val parsed = JsonValues.parse(checkNotNull(rendered.body)).jsonObject
        assertEquals("chapters.discovered", parsed.text("event"))
        assertEquals("Ação \"Total\" & mais", parsed.text("title"))
        assertEquals("Capítulo 51\nCapítulo 52\n", parsed.text("message"))
        assertEquals("https://app.example/manga/x/lib-1", parsed.text("link"))

        val intervention =
            renderer.render(
                webhook(body = body, headers = listOf(WebhookHeader("Content-Type", "application/json"))),
                mapOf(
                    "event" to "intervention.required",
                    "intervention" to mapOf("sourceId" to "pt.toonlivre", "reason" to "CHALLENGE", "link" to "https://app.example/i/1"),
                ),
            )
        val notice = JsonValues.parse(checkNotNull(intervention.body)).jsonObject
        assertEquals("Manga Happiness", notice.text("title"))
        assertEquals("pt.toonlivre: CHALLENGE", notice.text("message"))
        assertEquals("https://app.example/i/1", notice.text("link"))
    }

    @Test
    fun `plain bodies and header values are inserted as they are`() {
        val rendered =
            renderer.render(
                webhook(
                    body = "{{work.title}}",
                    headers = listOf(WebhookHeader("Click", "{{work.link}}"), WebhookHeader("Title", "{{work.title}}")),
                ),
                context,
            )
        assertEquals("Ação \"Total\" & mais", rendered.body)
        assertEquals(listOf("Click" to "https://app.example/manga/x/lib-1", "Title" to "Ação \"Total\" & mais"), rendered.headers)
    }

    @Test
    fun `missing and empty values render nothing and empty sections are skipped`() {
        val rendered =
            renderer.render(
                webhook(body = "[{{missing.value}}]{{#download.error}}failed: {{download.error}}{{/download.error}}"),
                context,
            )
        assertEquals("[]", rendered.body)
        assertNull(renderer.render(webhook(), context).body)
    }

    @Test
    fun `invalid templates and URLs are typed violations`() {
        assertEquals(
            WebhookRuleViolation.INVALID_TEMPLATE,
            assertThrows<WebhookRuleViolation> { renderer.render(webhook(body = "{{#error}} never closed"), context) }.code,
        )
        for (url in listOf("ftp://files.example/x", "https://user:secret@hooks.example/x", "not a url", "https:///nohost")) {
            assertEquals(
                WebhookRuleViolation.INVALID_URL,
                assertThrows<WebhookRuleViolation> {
                    renderer.render(webhook(url = url), context)
                }.code,
                url,
            )
        }
    }

    @Test
    fun `rendered header values cannot break lines`() {
        val broken = context + ("work" to mapOf("title" to "a\r\nInjected: yes"))
        val failure =
            assertThrows<WebhookRuleViolation> {
                renderer.render(
                    webhook(headers = listOf(WebhookHeader("Title", "{{work.title}}"))),
                    broken,
                )
            }
        assertEquals(WebhookRuleViolation.INVALID_HEADER, failure.code)
    }

    @Test
    fun `header names are tokens the client does not control`() {
        assertEquals(WebhookRuleViolation.RESTRICTED_HEADER, assertThrows<WebhookRuleViolation> { WebhookHeader("Host", "x") }.code)
        assertEquals(WebhookRuleViolation.INVALID_HEADER, assertThrows<WebhookRuleViolation> { WebhookHeader("Bad Name", "x") }.code)
        assertEquals(WebhookRuleViolation.INVALID_HEADER, assertThrows<WebhookRuleViolation> { WebhookHeader("X-Ok", "a\nb") }.code)
    }
}
