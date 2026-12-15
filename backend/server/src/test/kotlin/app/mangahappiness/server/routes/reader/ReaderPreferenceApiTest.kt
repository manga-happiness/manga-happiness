package app.mangahappiness.server.routes.reader

import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

@Timeout(120)
class ReaderPreferenceApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()

    private fun start(): TestServer = TestServer.start(directory)

    private fun TestServer.call(
        path: String,
        cookie: String,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI(base + path)).timeout(Duration.ofSeconds(30)).header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString()).also {
            assertTrue(
                it
                    .headers()
                    .firstValue("Cache-Control")
                    .orElse("")
                    .contains("no-store"),
                "$method $path must not be cached",
            )
        }
    }

    private fun HttpResponse<String>.tree(): JsonNode = TestJson.readTree(body())

    private fun options(
        mode: String = "automatic",
        direction: String = "rtl",
        doublePage: Boolean = false,
        start: String = "1",
        fit: String = "screen",
    ) = """{"mode":"$mode","direction":"$direction","doublePage":$doublePage,"doublePageStart":$start,"fit":"$fit"}"""

    private fun TestServer.reader(
        admin: String,
        name: String,
    ): String {
        val created =
            http.send(
                HttpRequest
                    .newBuilder(URI("$base/api/users"))
                    .header("Cookie", admin)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""{"username":"$name","password":"$name-password","role":"reader"}"""))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        assertEquals(200, created.statusCode(), created.body())
        return TestSessions.signIn("$base/api", "/auth/login", name, "$name-password")
    }

    @Test
    fun `each user keeps defaults and work customizations of their own`() {
        start().use { app ->
            // A fresh volume: complete the setup here instead of reusing a cookie cached for this port.
            val admin = TestSessions.signIn("${app.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val ana = app.reader(admin, "ana")
            val bia = app.reader(admin, "bia")
            val work = "/api/me/reader-preferences/works?sourceId=toon&mangaId=18446744073709551615"
            val effective = "/api/me/reader-preferences/effective?sourceId=toon&mangaId=18446744073709551615"

            val initial = app.call("/api/me/reader-preferences", ana).tree()
            assertEquals("automatic", initial.path("mode").asString())
            assertEquals("rtl", initial.path("direction").asString())
            assertFalse(initial.path("doublePage").asBoolean())
            assertEquals(1, initial.path("doublePageStart").asInt())
            assertEquals("screen", initial.path("fit").asString())
            assertFalse(
                app
                    .call(effective, ana)
                    .tree()
                    .path("customized")
                    .asBoolean(),
            )

            val saved = app.call("/api/me/reader-preferences", ana, "PUT", options(doublePage = true, start = "2"))
            assertEquals(200, saved.statusCode(), saved.body())
            assertEquals("automatic", saved.tree().path("mode").asString())
            assertEquals(
                2,
                app
                    .call("/api/me/reader-preferences", ana)
                    .tree()
                    .path("doublePageStart")
                    .asInt(),
            )
            assertEquals(
                1,
                app
                    .call("/api/me/reader-preferences", bia)
                    .tree()
                    .path("doublePageStart")
                    .asInt(),
            )

            val customized = app.call(work, ana, "PUT", options(direction = "ltr"))
            assertEquals(200, customized.statusCode(), customized.body())
            assertEquals("automatic", customized.tree().path("mode").asString())
            assertTrue(customized.tree().path("customized").asBoolean())
            assertEquals(
                "ltr",
                app
                    .call(effective, ana)
                    .tree()
                    .path("direction")
                    .asString(),
            )
            assertEquals(
                "rtl",
                app
                    .call(effective, bia)
                    .tree()
                    .path("direction")
                    .asString(),
            )
            assertFalse(
                app
                    .call(effective, bia)
                    .tree()
                    .path("customized")
                    .asBoolean(),
            )

            // Invalid values are typed errors and leave saved preferences unchanged.
            for ((body, code) in listOf(
                options(start = "0") to "INVALID_DOUBLE_PAGE_START",
                options(mode = "scroll") to "INVALID_READER_MODE",
                options(direction = "up") to "INVALID_READER_DIRECTION",
                options(fit = "cover") to "INVALID_READER_FIT",
                options(start = "1.5") to "INVALID_REQUEST",
                """{"mode":"paged"}""" to "INVALID_REQUEST",
            )) {
                val rejected = app.call("/api/me/reader-preferences", ana, "PUT", body)
                assertEquals(400, rejected.statusCode(), body)
                assertEquals(code, rejected.tree().path("code").asString(), body)
                assertEquals(400, app.call(work, ana, "PUT", body).statusCode(), body)
            }
            assertEquals(
                2,
                app
                    .call("/api/me/reader-preferences", ana)
                    .tree()
                    .path("doublePageStart")
                    .asInt(),
            )
            assertEquals(
                "ltr",
                app
                    .call(effective, ana)
                    .tree()
                    .path("direction")
                    .asString(),
            )
            assertEquals(400, app.call("/api/me/reader-preferences/effective?sourceId=toon", ana).statusCode())

            // Use default for one work answers the options it now opens with.
            val reset = app.call(work, ana, "DELETE")
            assertEquals(200, reset.statusCode())
            assertFalse(reset.tree().path("customized").asBoolean())
            assertEquals(2, reset.tree().path("doublePageStart").asInt())

            // Apply to all works deletes only the caller's customizations.
            app.call(work, ana, "PUT", options(mode = "vertical"))
            app.call("/api/me/reader-preferences/works?sourceId=toon&mangaId=2", ana, "PUT", options(mode = "vertical"))
            app.call(work, bia, "PUT", options(fit = "width"))
            val discarded = app.call("/api/me/reader-preferences/works/all", ana, "DELETE")
            assertEquals(200, discarded.statusCode())
            assertEquals(2, discarded.tree().path("deleted").asInt())
            assertFalse(
                app
                    .call(effective, ana)
                    .tree()
                    .path("customized")
                    .asBoolean(),
            )
            assertEquals(
                "width",
                app
                    .call(effective, bia)
                    .tree()
                    .path("fit")
                    .asString(),
            )
            assertTrue(
                app
                    .call(effective, bia)
                    .tree()
                    .path("customized")
                    .asBoolean(),
            )
        }
    }
}
