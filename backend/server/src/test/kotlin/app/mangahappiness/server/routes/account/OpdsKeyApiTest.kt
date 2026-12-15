package app.mangahappiness.server.routes.account

import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

/** The OPDS scope and options of personal keys, and the OPDS NSFW preference, managed with the session. */
class OpdsKeyApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()

    private fun start(): TestServer =
        TestServer.start(
            directory,
            properties =
                mapOf(
                    "manga.data-directory" to directory.resolve("business").toString(),
                    "manga.scheduler-enabled" to "false",
                ),
        )

    private fun TestServer.call(
        path: String,
        method: String = "GET",
        body: String? = null,
        cookie: String? = null,
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path")).timeout(Duration.ofSeconds(60))
        if (body != null) builder.header("Content-Type", "application/json")
        if (cookie != null) builder.header("Cookie", cookie)
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.tree(): JsonNode = TestJson.readTree(body())

    private fun TestServer.user(
        admin: String,
        name: String,
        role: String,
    ): String {
        val created = call("/api/users", "POST", """{"username":"$name","password":"$name-password","role":"$role"}""", admin)
        assertEquals(200, created.statusCode(), created.body())
        return TestSessions.signIn("http://127.0.0.1:$port/api", "/auth/login", name, "$name-password")
    }

    @Test
    fun `keys gain OPDS only on request, with the default options, and edits keep the key`() {
        start().use { app ->
            val admin = TestSessions.signIn("http://127.0.0.1:${app.port}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val reader = app.user(admin, "leitor", "reader")
            val curator = app.user(admin, "curadora", "curator")

            val plain = app.call("/api/me/reading-api-keys", "POST", """{"name":"Phone"}""", reader).tree().path("key")
            assertEquals(listOf("reading"), plain.path("scopes").let { s -> (0 until s.size()).map { s.path(it).asString() } })

            val created = app.call("/api/me/reading-api-keys", "POST", """{"name":"Tablet","scopes":["reading","opds"]}""", reader)
            assertEquals(201, created.statusCode(), created.body())
            val key = created.tree().path("key")
            val id = key.path("id").asString()
            val opds = key.path("opds")
            assertTrue(opds.path("recordProgress").asBoolean())
            assertFalse(opds.path("markReadOnDownload").asBoolean())
            assertTrue(opds.path("titleState").asBoolean())
            assertEquals("modern", opds.path("cbzMediaType").asString())
            assertEquals(0, opds.path("automations").size())

            val options =
                """{"recordProgress":false,"markReadOnDownload":true,"titleState":false,""" +
                    """"cbzMediaType":"legacy","automations":["removal"]}"""
            val saved = app.call("/api/me/reading-api-keys/$id/opds", "PUT", options, reader)
            assertEquals(200, saved.statusCode(), saved.body())
            assertTrue(
                saved
                    .headers()
                    .firstValue("Cache-Control")
                    .orElse("")
                    .contains("no-store"),
            )
            assertEquals(id, saved.tree().path("id").asString())
            assertFalse(saved.body().contains("mhk_"), "the secret is never shown again")
            val listed = app.call("/api/me/reading-api-keys", cookie = reader).tree()
            val reloaded = (0 until listed.size()).map(listed::path).single { it.path("id").asString() == id }.path("opds")
            assertEquals("legacy", reloaded.path("cbzMediaType").asString())
            assertEquals("removal", reloaded.path("automations").path(0).asString())
            assertFalse(reloaded.path("recordProgress").asBoolean())

            // A reader cannot choose readahead, and another account never reaches the key.
            val readahead = options.replace("\"removal\"", "\"readahead\"")
            val refused = app.call("/api/me/reading-api-keys/$id/opds", "PUT", readahead, reader)
            assertEquals(400, refused.statusCode())
            assertEquals("API_KEY_INVALID_AUTOMATION", refused.tree().path("code").asString())
            val foreign = app.call("/api/me/reading-api-keys/$id/opds", "PUT", options, curator)
            assertEquals(404, foreign.statusCode())
            assertEquals("API_KEY_NOT_FOUND", foreign.tree().path("code").asString())
            assertEquals(400, app.call("/api/me/reading-api-keys/$id/opds", "PUT", options.replace("legacy", "zip"), reader).statusCode())
        }
    }

    @Test
    fun `the automations offered follow the role`() {
        start().use { app ->
            val admin = TestSessions.signIn("http://127.0.0.1:${app.port}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val reader = app.user(admin, "leitor", "reader")
            val curator = app.user(admin, "curadora", "curator")

            fun ids(cookie: String): List<String> {
                val choices = app.call("/api/me/reading-api-keys/opds-choices", cookie = cookie).tree().path("automations")
                return (0 until choices.size()).map { choices.path(it).path("id").asString() }
            }
            assertEquals(listOf("removal"), ids(reader))
            assertEquals(listOf("readahead", "removal"), ids(curator))
            val created =
                app.call(
                    "/api/me/reading-api-keys",
                    "POST",
                    """{"name":"Tablet","scopes":["opds"],"opds":{"recordProgress":true,"markReadOnDownload":false,"titleState":true,"cbzMediaType":"modern","automations":["readahead"]}}""",
                    curator,
                )
            assertEquals(201, created.statusCode(), created.body())
            assertEquals(
                "readahead",
                created
                    .tree()
                    .path("key")
                    .path("opds")
                    .path("automations")
                    .path(0)
                    .asString(),
            )
        }
    }

    @Test
    fun `the OPDS NSFW preference starts on and stays independent of library filters`() {
        start().use { app ->
            val admin = TestSessions.signIn("http://127.0.0.1:${app.port}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val initial = app.call("/api/me/nsfw-preference", cookie = admin).tree()
            assertEquals(1, initial.size())
            assertTrue(initial.path("hideNsfwOpds").asBoolean())
            val lists = app.call("/api/me/library/filters", "PATCH", """{"hideNsfw":false}""", admin).tree()
            assertFalse(lists.path("hideNsfw").asBoolean())
            val afterListChange = app.call("/api/me/nsfw-preference", cookie = admin).tree()
            assertTrue(afterListChange.path("hideNsfwOpds").asBoolean())
            val opds = app.call("/api/me/nsfw-preference", "PUT", """{"hideNsfwOpds":false}""", admin).tree()
            assertEquals(1, opds.size())
            assertFalse(opds.path("hideNsfwOpds").asBoolean())
        }
    }
}
