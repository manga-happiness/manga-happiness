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
    fun `each account hides NSFW by default and keeps its own preference`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val reader = app.user(admin, "lia", "reader")
            val path = "/me/nsfw-preference"

            assertEquals(true, TestJson.readTree(app.call(path, reader).body()).path("hideNsfw").asBoolean())
            val saved = app.call(path, reader, "PUT", """{"hideNsfw":false}""")
            assertEquals(200, saved.statusCode(), saved.body())
            assertEquals(false, TestJson.readTree(app.call(path, reader).body()).path("hideNsfw").asBoolean())
            assertEquals(true, TestJson.readTree(app.call(path, admin).body()).path("hideNsfw").asBoolean())
        }
    }
}
