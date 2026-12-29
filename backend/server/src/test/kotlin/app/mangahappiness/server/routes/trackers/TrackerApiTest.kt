package app.mangahappiness.server.routes.trackers

import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.session
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.time.Duration

@Timeout(120)
class TrackerApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson
    private val http = HttpClient.newHttpClient()

    private fun start(vararg extra: Pair<String, String>): TestServer =
        TestServer.start(
            directory,
            properties =
                mapOf(
                    "manga.data-directory" to directory.resolve("business").toString(),
                    "manga.download-directory" to directory.resolve("downloads").toString(),
                    "manga.scheduler-enabled" to "false",
                ) + extra,
        )

    private fun TestServer.call(
        path: String,
        cookie: String?,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI(base + path)).timeout(Duration.ofSeconds(30))
        if (cookie != null) builder.header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        if (method != "GET") builder.header("Origin", base)
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.tree(): JsonNode = json.readTree(body())

    private fun TestServer.reader(
        admin: String,
        name: String,
    ): String {
        val created = call("/api/users", admin, "POST", """{"username":"$name","password":"$name-password","role":"reader"}""")
        assertEquals(200, created.statusCode(), created.body())
        return TestSessions.signIn("$base/api", "/auth/login", name, "$name-password")
    }

    /** Runs [block] with the base of a simulated MyAnimeList whose authorization page answers [status]. */
    private fun authorizationPage(
        status: () -> Int,
        block: (String) -> Unit,
    ) {
        val page = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        page.createContext("/v1/oauth2/authorize") { exchange -> exchange.use { it.sendResponseHeaders(status(), -1) } }
        page.start()
        try {
            block("http://127.0.0.1:${page.address.port}/v1/oauth2")
        } finally {
            page.stop(0)
        }
    }

    @Test
    fun `an authorization the service refuses answers the address to register`() =
        authorizationPage({ 401 }) { authBase ->
            start("manga.trackers.myanimelist.auth-base" to authBase).use { app ->
                val admin = TestSessions.signIn("${app.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
                app.call("/api/settings/trackers/myanimelist", admin, "PUT", """{"clientId":"fixture-client"}""")
                val refused = app.call("/api/me/trackers/myanimelist/authorize", admin, "POST", "{}")
                assertEquals(422, refused.statusCode(), refused.body())
                assertEquals("TRACKER_REDIRECT_REFUSED", refused.tree().path("code").asString())
                assertEquals("${app.base}/trackers/callback/myanimelist", refused.tree().path("redirectUri").asString())
            }
        }

    @Test
    fun `a reader lists providers and starts an authorization bound to the application origin`() =
        authorizationPage({ 302 }) { authBase ->
            start("manga.trackers.myanimelist.auth-base" to authBase).use { app ->
                val admin = TestSessions.signIn("${app.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
                val reader = app.reader(admin, "ana")
                // Only administrators configure the client; the secret is write-only.
                val denied = app.call("/api/settings/trackers/myanimelist", reader, "PUT", """{"clientId":"fixture-client"}""")
                assertEquals(403, denied.statusCode())
                val saved =
                    app.call(
                        "/api/settings/trackers/myanimelist",
                        admin,
                        "PUT",
                        """{"clientId":"fixture-client","clientSecret":"fixture-secret","keepSecret":false}""",
                    )
                assertEquals(200, saved.statusCode(), saved.body())
                assertEquals("fixture-client", saved.tree().path("clientId").asString())
                assertTrue(saved.tree().path("secretSet").asBoolean())
                assertFalse(saved.body().contains("fixture-secret"))
                val kept = app.call("/api/settings/trackers/myanimelist", admin, "PUT", """{"clientId":"fixture-client"}""")
                assertTrue(kept.tree().path("secretSet").asBoolean(), "an omitted secret is kept")
                val clients = app.call("/api/settings/trackers", admin)
                assertTrue(
                    clients
                        .headers()
                        .firstValue("Cache-Control")
                        .orElse("")
                        .contains("no-store"),
                )
                assertFalse(clients.body().contains("fixture-secret"))
                val registrable = clients.tree().path("clients")
                assertEquals(
                    setOf("myanimelist", "anilist", "kitsu"),
                    (0 until registrable.size()).map { registrable.path(it).path("provider").asString() }.toSet(),
                )
                assertEquals(
                    setOf("kitsu"),
                    (0 until registrable.size())
                        .map { registrable.path(it) }
                        .filterNot { it.path("required").asBoolean() }
                        .map { it.path("provider").asString() }
                        .toSet(),
                    "Kitsu needs nothing on the server",
                )
                assertEquals("http://localhost:8080", clients.tree().path("publicUrl").asString())
                val listed = app.call("/api/me/trackers", reader)
                assertEquals(200, listed.statusCode())
                assertTrue(
                    listed
                        .headers()
                        .firstValue("Cache-Control")
                        .orElse("")
                        .contains("no-store"),
                )
                val provider = listed.tree().path("providers").first { it.path("id").asString() == "myanimelist" }
                assertTrue(provider.path("available").asBoolean())
                assertEquals("oauth", provider.path("auth").asString())
                assertEquals(0, listed.tree().path("connections").size())

                val started = app.call("/api/me/trackers/myanimelist/authorize", reader, "POST", "{}")
                assertEquals(200, started.statusCode(), started.body())
                val url = URI(started.tree().path("authorizationUrl").asString())
                assertTrue(url.toString().startsWith("$authBase/authorize?"))
                val query =
                    url.rawQuery.split('&').associate {
                        val (key, value) = it.split('=', limit = 2)
                        key to URLDecoder.decode(value, StandardCharsets.UTF_8)
                    }
                assertEquals("fixture-client", query["client_id"])
                assertEquals("${app.base}/trackers/callback/myanimelist", query["redirect_uri"])
                assertFalse(started.body().contains("code_verifier"))

                // Another session cannot finish it, and a used or unknown state is refused.
                val other = TestSessions.signIn("${app.base}/api", "/auth/login", "ana", "ana-password")
                val stolen =
                    app.call(
                        "/api/me/trackers/oauth/complete",
                        other,
                        "POST",
                        """{"provider":"myanimelist","code":"code","state":"${query["state"]}"}""",
                    )
                assertEquals(409, stolen.statusCode())
                assertEquals("TRACKER_AUTHORIZATION_EXPIRED", stolen.tree().path("code").asString())
                assertEquals(404, app.call("/api/me/trackers/connections/unknown/test", reader, "POST").statusCode())
                assertEquals(401, app.call("/api/me/trackers", null).statusCode())
            }
        }

    @Test
    fun `a provider without a configured client is listed as unavailable`() {
        start().use { app ->
            val admin = TestSessions.signIn("${app.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val provider =
                app
                    .call("/api/me/trackers", admin)
                    .tree()
                    .path("providers")
                    .first { it.path("id").asString() == "myanimelist" }
            assertFalse(provider.path("available").asBoolean())
            val refused = app.call("/api/me/trackers/myanimelist/authorize", admin, "POST", "{}")
            assertEquals(409, refused.statusCode())
            assertEquals("TRACKER_NOT_CONFIGURED", refused.tree().path("code").asString())
            assertEquals(409, app.call("/api/settings/trackers/myanimelist/test", admin, "POST").statusCode())
            // Typed values are tested without being saved.
            val typed = app.call("/api/settings/trackers/myanimelist/test", admin, "POST", """{"clientId":"not saved"}""")
            assertEquals(400, typed.statusCode())
            assertEquals("INVALID_TRACKER_CLIENT", typed.tree().path("code").asString())
            val listed =
                app
                    .call("/api/settings/trackers", admin)
                    .tree()
                    .path("clients")
                    .first()
            assertTrue(listed.path("clientId").isNull)
            assertFalse(listed.path("secretSet").asBoolean())

            // Work links are personal: an unknown connection is refused and a work outside the library is not synchronized.
            val work = "?sourceId=toon&mangaId=42"
            assertEquals(
                0,
                app
                    .call("/api/me/tracker-links$work", admin)
                    .tree()
                    .path("links")
                    .size(),
            )
            val link =
                app.call(
                    "/api/me/tracker-links$work",
                    admin,
                    "PUT",
                    """{"connectionId":"00000000-0000-0000-0000-000000000000","remoteId":"1","title":"x"}""",
                )
            assertEquals(404, link.statusCode())
            assertEquals("TRACKER_CONNECTION_NOT_FOUND", link.tree().path("code").asString())
            val sync = app.call("/api/me/tracker-links/sync$work", admin, "POST")
            assertEquals(409, sync.statusCode())
            assertEquals("TRACKER_WORK_NOT_IN_LIBRARY", sync.tree().path("code").asString())
        }
    }
}
