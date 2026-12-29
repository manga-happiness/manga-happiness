package app.mangahappiness.server.http

import app.mangahappiness.server.security.SessionCookies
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
import java.net.URLDecoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Base64

/** The application mounted under `MANGA_BASE_PATH` (`manga.base-path`), and unchanged without it. */
@Timeout(120)
class BasePathServingTest {
    @TempDir lateinit var directory: Path

    private val http = HttpClient.newHttpClient()

    @Test
    fun `routes answer only under the prefix and the bare prefix redirects`() =
        withPrefix { server ->
            assertEquals(200, send(server, "/exemplo/api/health").statusCode())
            for (path in listOf("/api/health", "/index.html", "/exemplo2/api/health", "/", "/exemploapi/health")) {
                val outside = send(server, path)
                assertEquals(404, outside.statusCode(), path)
                assertEquals("", outside.body(), path)
            }
            assertEquals(404, send(server, "/api/setup", "POST", "{}").statusCode())
            val bare = send(server, "/exemplo?x=1")
            assertEquals(301, bare.statusCode())
            assertEquals("/exemplo/?x=1", bare.headers().firstValue("Location").orElse(null))
            assertEquals("/exemplo/", send(server, "/exemplo").headers().firstValue("Location").orElse(null))
            assertEquals(200, send(server, "/exemplo/").statusCode())
            // A forwarded prefix header never changes where the application lives.
            assertEquals(404, send(server, "/api/health", headers = mapOf("X-Forwarded-Prefix" to "/")).statusCode())
        }

    @Test
    fun `without a prefix the root is served as before`() {
        TestServer.start(directory, properties = mapOf("manga.base-path" to "/")).use { server ->
            assertEquals(200, send(server, "/api/health").statusCode())
            assertEquals(200, send(server, "/").statusCode())
            assertEquals(404, send(server, "/exemplo/api/health").statusCode())
            val login = send(server, "/api/setup", "POST", CREDENTIALS)
            assertEquals("Path=/", cookiePath(login))
        }
    }

    @Test
    fun `access rules apply to the path below the prefix`() =
        withPrefix { server ->
            assertEquals(409, send(server, "/exemplo/api/downloads").statusCode())
            val setup = send(server, "/exemplo/api/setup", "POST", CREDENTIALS)
            assertEquals(200, setup.statusCode(), setup.body())
            assertEquals("Path=/exemplo/", cookiePath(setup))
            val cookie = TestSessions.sessionCookie(setup)

            val anonymous = send(server, "/exemplo/api/downloads")
            assertEquals(401, anonymous.statusCode())
            assertTrue(anonymous.body().contains("UNAUTHENTICATED"), anonymous.body())
            assertEquals(200, send(server, "/exemplo/api/downloads", cookie = cookie).statusCode())

            val crossSite = mapOf("Origin" to "https://elsewhere.example")
            val created = send(server, "/exemplo/api/me/reading-api-keys", "POST", """{"name":"Phone"}""", cookie, crossSite)
            assertEquals(403, created.statusCode())
            val desktop = send(server, "/exemplo/api/interventions/unknown/desktop?ticket=t", cookie = cookie, headers = crossSite)
            assertEquals(403, desktop.statusCode())

            assertEquals(401, send(server, "/exemplo/api/reading/v1/manga").statusCode())
            assertEquals(401, send(server, "/exemplo/api/reading/v1/manga", cookie = cookie).statusCode())
            val key = send(server, "/exemplo/api/me/reading-api-keys", "POST", """{"name":"Phone"}""", cookie)
            assertEquals(201, key.statusCode(), key.body())
            val secret = TestJson.readTree(key.body()).path("secret").asString()
            val listed = send(server, "/exemplo/api/reading/v1/manga", headers = mapOf("X-API-Key" to secret))
            assertEquals(200, listed.statusCode(), listed.body())
            assertEquals(200, send(server, "/exemplo/api/reading/v1/docs").statusCode())

            val logout = send(server, "/exemplo/api/auth/logout", "POST", cookie = cookie)
            assertEquals("Path=/exemplo/", cookiePath(logout))
        }

    @Test
    fun `tracker links carry the prefix after the public origin`() =
        // Nothing listens at the simulated service, so the authorization starts without its answer.
        withPrefix(
            mapOf("manga.public-url" to "https://host/", "manga.trackers.myanimelist.auth-base" to "http://127.0.0.1:1/v1/oauth2"),
        ) { server ->
            val cookie = TestSessions.sessionCookie(send(server, "/exemplo/api/setup", "POST", CREDENTIALS))
            val clients = send(server, "/exemplo/api/settings/trackers", cookie = cookie)
            assertEquals("https://host/exemplo", TestJson.readTree(clients.body()).path("publicUrl").asString())
            val saved = send(server, "/exemplo/api/settings/trackers/myanimelist", "PUT", """{"clientId":"fixture-client"}""", cookie)
            assertEquals(200, saved.statusCode(), saved.body())
            val started =
                send(
                    server,
                    "/exemplo/api/me/trackers/myanimelist/authorize",
                    "POST",
                    "{}",
                    cookie,
                    mapOf("Origin" to "https://host"),
                )
            assertEquals(200, started.statusCode(), started.body())
            val url = URI(TestJson.readTree(started.body()).path("authorizationUrl").asString())
            val redirect =
                url.rawQuery
                    .split('&')
                    .map { it.split('=', limit = 2) }
                    .first { it[0] == "redirect_uri" }
                    .let { URLDecoder.decode(it[1], StandardCharsets.UTF_8) }
            assertEquals("https://host/exemplo/trackers/callback/myanimelist", redirect)
        }

    @Test
    fun `the OPDS catalog answers only under the prefix and its links carry it`() =
        withPrefix { server ->
            val cookie = TestSessions.sessionCookie(send(server, "/exemplo/api/setup", "POST", CREDENTIALS))
            val created = send(server, "/exemplo/api/me/reading-api-keys", "POST", """{"name":"Tablet","scopes":["opds"]}""", cookie)
            assertEquals(201, created.statusCode(), created.body())
            val key = TestJson.readTree(created.body()).path("secret").asString()
            val basic = mapOf("Authorization" to "Basic " + Base64.getEncoder().encodeToString("opds:$key".toByteArray()))
            val outside = send(server, "/api/opds/v1.2", headers = basic)
            assertEquals(404, outside.statusCode())
            assertEquals("", outside.headers().firstValue("WWW-Authenticate").orElse(""))
            val root = send(server, "/exemplo/api/opds/v1.2", headers = basic)
            assertEquals(200, root.statusCode(), root.body())
            val hrefs = Regex("""href="([^"]+)"""").findAll(root.body()).map { it.groupValues[1] }.toList()
            assertTrue(hrefs.isNotEmpty())
            hrefs.forEach { assertTrue(it.startsWith("/exemplo/api/opds/v1.2"), it) }
        }

    @Test
    fun `failure logs keep the received path without the query`() =
        // An index without `<base href="/"` cannot carry the prefix: its pages answer 500.
        withPrefix(index = "<!doctype html><title>SPA</title>") { server ->
            val cookie = TestSessions.sessionCookie(send(server, "/exemplo/api/setup", "POST", CREDENTIALS))
            assertEquals(500, send(server, "/exemplo/server-library?page=2").statusCode())
            val logs = send(server, "/exemplo/api/logs?text=server-library", cookie = cookie)
            assertEquals(200, logs.statusCode(), logs.body())
            val messages = TestJson.readTree(logs.body()).path("records").map { it.path("message").asString() }
            assertTrue(messages.any { it.startsWith("GET /exemplo/server-library failed") }, messages.toString())
            assertFalse(messages.any { "page=2" in it }, messages.toString())
        }

    private fun withPrefix(
        properties: Map<String, String> = emptyMap(),
        index: String = INDEX,
        block: (TestServer) -> Unit,
    ) {
        val static = Files.createDirectories(directory.resolve("static"))
        Files.writeString(static.resolve("index.html"), index)
        TestServer.start(directory, properties = mapOf("manga.base-path" to "exemplo/") + properties).use(block)
    }

    private fun send(
        server: TestServer,
        path: String,
        method: String = "GET",
        body: String? = null,
        cookie: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI(server.base + path))
                .timeout(Duration.ofSeconds(30))
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        if (body != null) request.header("Content-Type", "application/json")
        cookie?.let { request.header("Cookie", it) }
        headers.forEach(request::header)
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun cookiePath(response: HttpResponse<*>): String? =
        response
            .headers()
            .allValues("Set-Cookie")
            .first { it.startsWith("${SessionCookies.NAME}=") }
            .split(';')
            .map(String::trim)
            .firstOrNull { it.startsWith("Path=") }

    private companion object {
        const val INDEX = "<!doctype html><base href=\"/\"><title>SPA</title>"
        val CREDENTIALS = """{"username":"${TestSessions.ADMIN}","password":"${TestSessions.PASSWORD}"}"""
    }
}
