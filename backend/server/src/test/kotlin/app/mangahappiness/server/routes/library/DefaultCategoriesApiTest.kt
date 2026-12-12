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

/** Server defaults are administrator configuration; every account keeps only its own personal defaults. */
@Timeout(120)
class DefaultCategoriesApiTest {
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

    private fun HttpResponse<String>.ids(): List<String> = TestJson.readTree(body()).path("categoryIds").map { it.asString() }

    private fun HttpResponse<String>.code(): String = TestJson.readTree(body()).path("code").asString()

    private fun HttpResponse<String>.id(): String = TestJson.readTree(body()).path("id").asString()

    @Test
    fun `administrators read and save the server defaults, others are refused`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val curator = app.user(admin, "caio", "curator")
            val reader = app.user(admin, "lia", "reader")
            val path = "/automation/default-categories"

            val empty = app.call(path, admin)
            assertEquals(200, empty.statusCode(), empty.body())
            assertEquals("no-store", empty.headers().firstValue("Cache-Control").orElse(null))
            assertEquals(emptyList<String>(), empty.ids())

            val weekly = app.call("/categories", curator, "POST", """{"name":"Semanal"}""").id()
            val reading = app.call("/categories", curator, "POST", """{"name":"Lendo"}""").id()
            val saved = app.call(path, admin, "PUT", """{"categoryIds":["$weekly","$reading"]}""")
            assertEquals(200, saved.statusCode(), saved.body())
            assertEquals(listOf(weekly, reading).sorted(), saved.ids())

            val unknown = app.call(path, admin, "PUT", """{"categoryIds":["$weekly","missing"]}""")
            assertEquals("CATEGORY_NOT_FOUND", unknown.code())
            assertEquals(listOf(weekly, reading).sorted(), app.call(path, admin).ids())

            for (cookie in listOf(curator, reader)) {
                assertEquals(403, app.call(path, cookie).statusCode())
                assertEquals(403, app.call(path, cookie, "PUT", """{"categoryIds":[]}""").statusCode())
            }
            assertEquals(listOf(weekly, reading).sorted(), app.call(path, admin).ids())

            // Removing a category takes it out of the defaults.
            assertEquals(204, app.call("/categories/$weekly", curator, "DELETE").statusCode())
            assertEquals(listOf(reading), app.call(path, admin).ids())
        }
    }

    @Test
    fun `each account reads and saves only its own personal defaults`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val reader = app.user(admin, "lia", "reader")
            val other = app.user(admin, "rui", "reader")
            val path = "/me/library/default-categories"

            assertEquals(emptyList<String>(), app.call(path, reader).ids())
            val reading = app.call("/me/categories", reader, "POST", """{"name":"Lendo"}""").id()
            val later = app.call("/me/categories", other, "POST", """{"name":"Depois"}""").id()

            val saved = app.call(path, reader, "PUT", """{"categoryIds":["$reading"]}""")
            assertEquals(200, saved.statusCode(), saved.body())
            assertEquals("no-store", saved.headers().firstValue("Cache-Control").orElse(null))
            assertEquals(listOf(reading), saved.ids())
            assertEquals(200, app.call(path, other, "PUT", """{"categoryIds":["$later"]}""").statusCode())

            assertEquals("CATEGORY_NOT_FOUND", app.call(path, reader, "PUT", """{"categoryIds":["$later"]}""").code())
            assertEquals(listOf(reading), app.call(path, reader).ids())
            assertEquals(listOf(later), app.call(path, other).ids())

            assertEquals(204, app.call("/me/categories/$reading", reader, "DELETE").statusCode())
            assertEquals(emptyList<String>(), app.call(path, reader).ids())
        }
    }
}
