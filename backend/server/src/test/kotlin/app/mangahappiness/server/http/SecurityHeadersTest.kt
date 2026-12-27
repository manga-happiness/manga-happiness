package app.mangahappiness.server.http

import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.Base64

/**
 * Every answer carries the security headers, with the application's content security policy
 * outside `/api`, the restrictive one under it, the Swagger page's with the hash of its own inline
 * script, and HSTS only over HTTPS.
 */
@Timeout(120)
class SecurityHeadersTest {
    @TempDir lateinit var directory: Path

    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()

    @Test
    fun `answers of the API, the application and its files carry the headers`() {
        val static = Files.createDirectories(directory.resolve("static"))
        Files.writeString(static.resolve("main-ABC123.js"), "console.log('app')")
        TestServer.start(directory).use { server ->
            val health = send(server, "/api/health")
            assertEquals(200, health.statusCode())
            assertSecured(health, API)

            for (path in listOf("/", "/login", "/index.html", "/main-ABC123.js")) {
                val page = send(server, path)
                assertEquals(200, page.statusCode(), path)
                assertSecured(page, SPA, path)
            }
            // Errors: an unknown file, an API call before the setup and without a session, and an unknown API route.
            val missing = send(server, "/missing-file.js")
            assertEquals(404, missing.statusCode())
            assertSecured(missing, SPA)
            val beforeSetup = send(server, "/api/me")
            assertEquals(409, beforeSetup.statusCode())
            assertSecured(beforeSetup, API)
            val cookie = TestSessions.cookie(server)
            val anonymous = send(server, "/api/me")
            assertEquals(401, anonymous.statusCode())
            assertSecured(anonymous, API)
            val unknown = send(server, "/api/unknown-route", cookie = cookie)
            assertEquals(404, unknown.statusCode())
            assertSecured(unknown, API)
            // The event stream, read only up to its headers.
            val events =
                http.send(
                    HttpRequest
                        .newBuilder(URI("${server.base}/api/events"))
                        .header("Cookie", cookie)
                        .GET()
                        .build(),
                    HttpResponse.BodyHandlers.ofInputStream(),
                )
            events.body().close()
            assertEquals(200, events.statusCode())
            assertTrue(
                events
                    .headers()
                    .firstValue("Content-Type")
                    .orElse("")
                    .startsWith("text/event-stream"),
            )
            assertSecured(events, API)
        }
    }

    @Test
    fun `answers of the deployment prefix gate carry the headers`() {
        val static = Files.createDirectories(directory.resolve("static"))
        Files.writeString(static.resolve("index.html"), "<!doctype html><base href=\"/\"><title>SPA</title>")
        TestServer.start(directory, properties = mapOf("manga.base-path" to "exemplo/")).use { server ->
            for (path in listOf("/api/health", "/index.html", "/")) {
                val outside = send(server, path)
                assertEquals(404, outside.statusCode(), path)
                assertSecured(outside, if (path.startsWith("/api/")) API else SPA, path)
            }
            val bare = send(server, "/exemplo")
            assertEquals(301, bare.statusCode())
            assertSecured(bare, SPA)
            assertSecured(send(server, "/exemplo/api/health"), API)
            assertSecured(send(server, "/exemplo/"), SPA)
            val docs = send(server, "/exemplo/api/reading/v1/docs")
            assertSecured(docs, docsPolicy(docs.body()))
        }
    }

    @Test
    fun `images keep a single nosniff and the API policy`() {
        val downloads = Files.createDirectories(directory.resolve("downloads")).toRealPath()
        TestServer.start(directory, downloads).use { server ->
            val cookie = TestSessions.cookie(server)
            val seed = ReadingLibraryFixture(server, downloads).also { it.install() }
            val work = seed.library.add(seed.snapshot("Work", "manga", listOf("ch1" to "1")))
            server
                .get<LibraryCoverStore>()
                .save(work.libraryId, work.bindingRevision, "image/png", ReadingLibraryFixture.png(8, 8), null)
            val cover = send(server, "/api/library/entries/${work.libraryId}/cover", cookie = cookie)
            assertEquals(200, cover.statusCode())
            assertEquals("image/png", cover.headers().firstValue("Content-Type").orElse(""))
            assertSecured(cover, API)
        }
    }

    @Test
    fun `the Swagger page allows only its own inline script`() {
        TestServer.start(directory).use { server ->
            val page = send(server, "/api/reading/v1/docs")
            assertEquals(200, page.statusCode())
            val policy = docsPolicy(page.body())
            assertSecured(page, policy)
            assertTrue(policy.contains("; script-src 'self' 'sha256-"), policy)
            val version = Regex("""docs/([^/]+)/swagger-ui-bundle\.js""").find(page.body())!!.groupValues[1]
            val asset = send(server, "/api/reading/v1/docs/$version/swagger-ui-bundle.js")
            assertEquals(200, asset.statusCode())
            assertSecured(asset, API)
        }
    }

    @Test
    fun `HSTS is sent only when the request is HTTPS`() {
        TestServer.start(directory).use { server ->
            for (path in listOf("/", "/api/health")) {
                val forwarded = send(server, path, headers = mapOf("X-Forwarded-Proto" to "https"))
                assertEquals(listOf("max-age=31536000"), forwarded.headers().allValues("Strict-Transport-Security"), path)
                for (headers in listOf(emptyMap(), mapOf("X-Forwarded-Proto" to "http"), mapOf("X-Forwarded-Proto" to "https, http"))) {
                    val plain = send(server, path, headers = headers)
                    assertEquals(emptyList<String>(), plain.headers().allValues("Strict-Transport-Security"), "$path $headers")
                }
            }
        }
    }

    /** The four headers of every answer, exactly once each, and [policy] as the only content security policy. */
    private fun assertSecured(
        response: HttpResponse<*>,
        policy: String,
        label: String = response.uri().path,
    ) {
        assertEquals(listOf("nosniff"), response.headers().allValues("X-Content-Type-Options"), label)
        assertEquals(listOf("same-origin"), response.headers().allValues("Referrer-Policy"), label)
        assertEquals(listOf("DENY"), response.headers().allValues("X-Frame-Options"), label)
        assertEquals(
            listOf("camera=(), microphone=(), geolocation=(), payment=(), usb=()"),
            response.headers().allValues("Permissions-Policy"),
            label,
        )
        assertEquals(listOf(policy), response.headers().allValues("Content-Security-Policy"), label)
        assertEquals(emptyList<String>(), response.headers().allValues("Strict-Transport-Security"), label)
    }

    /** The application policy with the hash of the page's inline script, computed from the served page. */
    private fun docsPolicy(page: String): String {
        val script = Regex("<script>([\\s\\S]*?)</script>").findAll(page).single().groupValues[1]
        val hash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(script.toByteArray()))
        return SPA.replace("script-src 'self'", "script-src 'self' 'sha256-$hash'")
    }

    private fun send(
        server: TestServer,
        path: String,
        cookie: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI(server.base + path)).timeout(Duration.ofSeconds(30)).GET()
        cookie?.let { request.header("Cookie", it) }
        headers.forEach(request::header)
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private companion object {
        const val SPA =
            "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; " +
                "connect-src 'self'; worker-src 'self' blob:; font-src 'self'; object-src 'none'; base-uri 'self'; " +
                "form-action 'self'; frame-ancestors 'none'"
        const val API = "default-src 'none'; frame-ancestors 'none'; sandbox"
    }
}
