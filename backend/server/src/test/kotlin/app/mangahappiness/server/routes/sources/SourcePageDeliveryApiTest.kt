package app.mangahappiness.server.routes.sources

import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

class SourcePageDeliveryApiTest {
    @TempDir
    lateinit var directory: Path

    private val http = HttpClient.newHttpClient()

    @Test
    fun `only administrators let a solver deliver the pages of an installed source`() {
        TestServer.start(directory).use { app ->
            val source =
                AvailableSource(
                    SourceDescriptor("example", "Example", "en-us", "1.0.0", emptyMap()),
                    1,
                    1,
                    "a".repeat(64),
                    1,
                    true,
                    null,
                    false,
                    SourcePackageReference("{}"),
                )
            assertTrue(
                app.get<SourceInstallationStore>().createInstallation(
                    SourceInstallation("example", "fixture", SourceOriginKind.LOCAL_BUNDLED, null, null, source, 1),
                ),
            )
            val admin = TestSessions.cookie(app)
            val path = "/api/sources/example/page-delivery"
            val initial = call(app, path, admin)
            assertEquals(200, initial.statusCode(), initial.body())
            assertEquals("no-store", initial.headers().firstValue("Cache-Control").orElse(""))
            // Off until someone turns it on, and nobody knows what a stopped runner supports.
            assertEquals("""{"allowed":false,"supported":null}""", initial.body())

            for ((role, read) in listOf("curator" to 200, "reader" to 403)) {
                val created = call(app, "/api/users", admin, "POST", """{"username":"$role","password":"role-password","role":"$role"}""")
                assertEquals(200, created.statusCode(), created.body())
                val cookie = TestSessions.signIn("${app.base}/api", "/auth/login", role, "role-password")
                assertEquals(read, call(app, path, cookie).statusCode(), role)
                assertEquals(403, call(app, path, cookie, "PUT", """{"allowed":true}""").statusCode(), role)
            }

            assertEquals(400, call(app, path, admin, "PUT", "{}").statusCode())
            assertEquals("""{"allowed":true,"supported":null}""", call(app, path, admin, "PUT", """{"allowed":true}""").body())
            assertEquals("""{"allowed":true,"supported":null}""", call(app, path, admin).body())

            for (method in listOf("GET", "PUT")) {
                val absent =
                    call(app, "/api/sources/absent/page-delivery", admin, method, """{"allowed":true}""".takeIf { method == "PUT" })
                assertEquals("SOURCE_NOT_INSTALLED", TestJson.readTree(absent.body()).path("code").asString(), method)
            }
        }
    }

    private fun call(
        server: TestServer,
        path: String,
        cookie: String,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI(server.base + path)).timeout(Duration.ofSeconds(30)).header("Cookie", cookie)
        if (body != null) request.header("Content-Type", "application/json")
        request.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }
}
