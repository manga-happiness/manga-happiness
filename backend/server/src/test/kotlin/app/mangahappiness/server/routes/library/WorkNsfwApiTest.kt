package app.mangahappiness.server.routes.library

import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture

/** NSFW classification routes: the server setting is administrator configuration, the preference is per account. */
@Timeout(120)
class WorkNsfwApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()

    private fun TestServer.call(
        path: String,
        cookie: String,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(URI("$base/api$path"))
                .timeout(Duration.ofSeconds(30))
                .header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun TestServer.user(
        admin: String,
        username: String,
        role: String,
    ): String {
        val created = call("/users", admin, "POST", """{"username":"$username","password":"$username-password","role":"$role"}""")
        assertEquals(200, created.statusCode(), created.body())
        return TestSessions.signIn("$base/api", "/auth/login", username, "$username-password")
    }

    private fun HttpResponse<String>.code(): String = TestJson.readTree(body()).path("code").asString()

    @Test
    fun `administrators change propagation and disable every work, others are refused`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val curator = app.user(admin, "caio", "curator")
            val reader = app.user(admin, "lia", "reader")
            val path = "/settings/work-nsfw"

            val initial = app.call(path, admin)
            assertEquals(200, initial.statusCode(), initial.body())
            assertEquals("no-store", initial.headers().firstValue("Cache-Control").orElse(null))
            assertEquals(true, TestJson.readTree(initial.body()).path("propagateSourceNsfw").asBoolean())
            val saved = app.call(path, admin, "PUT", """{"propagateSourceNsfw":false}""")
            assertEquals(200, saved.statusCode(), saved.body())
            assertEquals(false, TestJson.readTree(app.call(path, admin).body()).path("propagateSourceNsfw").asBoolean())

            val disabled = app.call("$path/disable-all", admin, "POST", "{}")
            assertEquals(200, disabled.statusCode(), disabled.body())
            assertEquals(0, TestJson.readTree(disabled.body()).path("changed").asInt())

            for (cookie in listOf(curator, reader)) {
                assertEquals(403, app.call(path, cookie).statusCode())
                assertEquals(403, app.call(path, cookie, "PUT", """{"propagateSourceNsfw":true}""").statusCode())
                assertEquals(403, app.call("$path/disable-all", cookie, "POST", "{}").statusCode())
            }
        }
    }

    @Test
    fun `curators edit a work's classification, readers are refused`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val curator = app.user(admin, "caio", "curator")
            val reader = app.user(admin, "lia", "reader")
            val body = """{"value":"NO","expected":"INHERIT"}"""

            assertEquals(403, app.call("/library/entries/missing/nsfw", reader, "PUT", body).statusCode())
            val missing = app.call("/library/entries/missing/nsfw", curator, "PUT", body)
            assertEquals(404, missing.statusCode(), missing.body())
            assertEquals("LIBRARY_NOT_FOUND", missing.code())
            assertEquals(
                400,
                app.call("/library/entries/missing/nsfw", curator, "PUT", """{"value":"MAYBE","expected":"NO"}""").statusCode(),
            )
        }
    }

    @Test
    fun `each account keeps separate library filter preferences`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val reader = app.user(admin, "lia", "reader")
            val curator = app.user(admin, "bia", "curator")
            val personal = "/me/library/filters"
            val server = "/library/filters"

            assertEquals(true, TestJson.readTree(app.call(personal, reader).body()).path("hideNsfw").isNull)
            assertEquals(403, app.call(server, reader).statusCode())
            assertEquals(403, app.call(server, reader, "PATCH", """{"hideNsfw":false}""").statusCode())
            assertEquals(200, app.call(server, curator, "PATCH", """{"hideNsfw":false,"statuses":["started"]}""").statusCode())
            assertEquals(200, app.call("/me/library/preferences", reader, "PUT", """{"autoAdd":true}""").statusCode())
            val saved = app.call(personal, reader, "PATCH", """{"hideNsfw":false,"sort":"title-desc","statuses":[]}""")
            assertEquals(200, saved.statusCode(), saved.body())
            val restored = TestJson.readTree(app.call(personal, reader).body())
            assertEquals(false, restored.path("hideNsfw").asBoolean())
            assertEquals("title-desc", restored.path("sort").asString())
            assertEquals(0, restored.path("statuses").size())
            assertEquals(true, TestJson.readTree(app.call("/me/library/preferences", reader).body()).path("autoAdd").asBoolean())
            assertEquals(true, TestJson.readTree(app.call(personal, curator).body()).path("hideNsfw").isNull)
            assertEquals(true, TestJson.readTree(app.call(server, admin).body()).path("hideNsfw").isNull)
            assertEquals(400, app.call(server, curator, "PATCH", """{"sort":"title-asc"}""").statusCode())
            assertEquals(400, app.call(personal, reader, "PATCH", """{"statuses":["other"]}""").statusCode())
            assertEquals(400, app.call(personal, reader, "PATCH", """{"sort":"other"}""").statusCode())
            assertEquals(restored, TestJson.readTree(app.call(personal, reader).body()))
        }
    }

    @Test
    fun `category selections use their own scope and simultaneous changes are merged`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val reader = app.user(admin, "lia", "reader")
            val personal = "/me/library/filters"
            val serverCategory = app.call("/categories", admin, "POST", """{"name":"Servidor"}""").categoryId()
            val ownCategory = app.call("/me/categories", reader, "POST", """{"name":"Minha"}""").categoryId()
            val otherCategory = app.call("/me/categories", admin, "POST", """{"name":"Outra"}""").categoryId()
            val changes =
                listOf(
                    """{"statuses":["started","downloaded"]}""",
                    """{"serverCategoryIds":["$serverCategory","$ownCategory","UNCATEGORIZED"]}""",
                    """{"personalCategoryIds":["$ownCategory","$otherCategory","UNCATEGORIZED"]}""",
                )
            val writes = changes.map { body -> CompletableFuture.supplyAsync { app.call(personal, reader, "PATCH", body) } }
            writes.forEach { assertEquals(200, it.join().statusCode()) }
            val saved = TestJson.readTree(app.call(personal, reader).body())
            assertEquals(setOf("started", "downloaded"), saved.path("statuses").map { it.asString() }.toSet())
            assertEquals(setOf(serverCategory, "UNCATEGORIZED"), saved.path("serverCategoryIds").map { it.asString() }.toSet())
            assertEquals(setOf(ownCategory, "UNCATEGORIZED"), saved.path("personalCategoryIds").map { it.asString() }.toSet())

            assertEquals(204, app.call("/me/categories/$ownCategory", reader, "DELETE").statusCode())
            assertEquals(204, app.call("/categories/$serverCategory", admin, "DELETE").statusCode())
            val restored = TestJson.readTree(app.call(personal, reader).body())
            assertEquals(listOf("UNCATEGORIZED"), restored.path("serverCategoryIds").map { it.asString() })
            assertEquals(listOf("UNCATEGORIZED"), restored.path("personalCategoryIds").map { it.asString() })
        }
    }

    private fun HttpResponse<String>.categoryId(): String {
        assertEquals(200, statusCode(), body())
        return TestJson.readTree(body()).path("id").asString()
    }
}
