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

/**
 * Library automation is server configuration, for administrators only; curators keep categories,
 * their assignment and a manual chapter check.
 */
@Timeout(120)
class AutomationAccessApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()

    private fun start(): TestServer = TestServer.start(directory)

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

    @Test
    fun `automation settings are for administrators and categories stay with curators`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val base = "${app.base}/api"
            val created = app.call("/users", admin, "POST", """{"username":"caio","password":"caio-password","role":"curator"}""")
            assertEquals(200, created.statusCode(), created.body())
            val curator = TestSessions.signIn(base, "/auth/login", "caio", "caio-password")
            val rule = """{"include":[],"exclude":[]}"""

            for ((path, method, body) in listOf(
                Triple("/automation/checks", "GET", null),
                Triple("/automation/downloads", "GET", null),
                Triple("/automation/removal", "GET", null),
                Triple("/automation/checks/settings", "PUT", """{"intervalHours":24}"""),
                Triple("/automation/checks/rule", "PUT", rule),
                Triple("/automation/downloads", "PUT", """{"downloadNew":true,"skipDuplicates":true,"rule":$rule}"""),
                Triple("/library/entries/lib-missing/check-schedule", "PUT", """{"mode":"AUTO","fixedDays":null}"""),
            )) {
                assertEquals(403, app.call(path, curator, method, body).statusCode(), "$method $path")
                assertEquals(true, app.call(path, admin, method, body).statusCode() != 403, "$method $path for the administrator")
            }

            val category = app.call("/categories", curator, "POST", """{"name":"Semanais"}""")
            assertEquals(200, category.statusCode(), category.body())
            assertEquals(200, app.call("/categories", curator).statusCode())
            assertEquals(200, app.call("/automation/checks/run", curator, "POST", "{}").statusCode())
        }
    }

    @Test
    fun `readahead settings are private to administrators and validate amounts`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val path = "/automation/readahead"
            val value = """{"count":5,"includeOnline":true,"skipRead":false}"""
            val rule = """{"include":[],"exclude":["UNCATEGORIZED"]}"""
            for (role in listOf("curator", "reader")) {
                val body = """{"username":"%s","password":"test-password","role":"%s"}""".format(role, role)
                assertEquals(200, app.call("/users", admin, "POST", body).statusCode())
                val cookie = TestSessions.signIn(app.base + "/api", "/auth/login", role, "test-password")
                assertEquals(403, app.call(path, cookie).statusCode())
                assertEquals(403, app.call(path, cookie, "PUT", value).statusCode())
                assertEquals(403, app.call(path + "/rule", cookie, "PUT", rule).statusCode())
            }
            val initial = app.call(path, admin)
            assertEquals(200, initial.statusCode())
            assertEquals("no-store", initial.headers().firstValue("Cache-Control").orElse(""))
            assertEquals(2, TestJson.readTree(initial.body()).path("count").asInt())
            val saved = app.call(path, admin, "PUT", value)
            assertEquals(200, saved.statusCode(), saved.body())
            assertEquals("no-store", saved.headers().firstValue("Cache-Control").orElse(""))
            assertEquals(5, TestJson.readTree(saved.body()).path("count").asInt())
            val ruleSaved = app.call(path + "/rule", admin, "PUT", rule)
            assertEquals(200, ruleSaved.statusCode(), ruleSaved.body())
            assertEquals("no-store", ruleSaved.headers().firstValue("Cache-Control").orElse(""))
            val invalid = app.call(path, admin, "PUT", value.replace("5", "3"))
            assertEquals(400, invalid.statusCode(), invalid.body())
            assertEquals(ruleSaved.body(), app.call(path, admin).body())
        }
    }
}
