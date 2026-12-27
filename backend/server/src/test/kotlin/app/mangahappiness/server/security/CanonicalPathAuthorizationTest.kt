package app.mangahappiness.server.security

import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

/**
 * Authorization sees the path the router uses: repeated slashes and percent-encoded letters reach
 * the same route and therefore need exactly the same credential, and an undeclared API path is a 404.
 */
class CanonicalPathAuthorizationTest {
    @TempDir lateinit var directory: Path

    private val http = HttpClient.newHttpClient()

    @Test
    fun `respelled paths need the credential of the route they reach`() {
        TestServer.start(directory).use { server ->
            val admin = TestSessions.cookie(server)
            val created =
                send(server, "POST", "/api/users", admin, """{"username":"reader","password":"reader-password","role":"reader"}""")
            assertEquals(200, created.statusCode(), created.body())
            val reader = TestSessions.signIn("${server.base}/api", "/auth/login", "reader", "reader-password")

            for (path in listOf("//api/users", "/api//users", "/%61pi/users", "/api/%75sers", "/%61%70%69/%75sers")) {
                val anonymous = send(server, "GET", path)
                assertEquals(401, anonymous.statusCode(), "GET $path without session")
                assertFalse(anonymous.body().contains("\"username\""), "GET $path leaked users")
                assertEquals(403, send(server, "GET", path, reader).statusCode(), "GET $path as a reader")
                assertEquals(200, send(server, "GET", path, admin).statusCode(), "GET $path as the administrator")
            }
            val creation = """{"username":"intruder","password":"intruder-password","role":"admin"}"""
            for (path in listOf("//api/users", "/%61pi/users")) {
                assertEquals(401, send(server, "POST", path, body = creation).statusCode(), "POST $path without session")
                assertEquals(403, send(server, "POST", path, reader, creation).statusCode(), "POST $path as a reader")
            }
            assertFalse(send(server, "GET", "/api/users", admin).body().contains("intruder"))
            assertEquals(401, send(server, "GET", "//api/logs").statusCode())
        }
    }

    @Test
    fun `an undeclared API path is not found`() {
        TestServer.start(directory).use { server ->
            val admin = TestSessions.cookie(server)
            assertEquals(404, send(server, "GET", "/api/does-not-exist", admin).statusCode())
            assertEquals(404, send(server, "GET", "/api/does-not-exist").statusCode())
            assertEquals(404, send(server, "GET", "/api/users/", admin).statusCode())
            assertEquals(405, send(server, "PATCH", "/api/users", admin).statusCode())
            assertTrue(rawStatusLine(server, "/api/users%").contains(" 400 "))
            assertTrue(rawStatusLine(server, "/%zzpi/users").contains(" 400 "))
        }
    }

    @Test
    fun `an encoded slash stays inside its identifier`() {
        TestServer.start(directory).use { server ->
            val admin = TestSessions.cookie(server)
            // A source id with a slash reaches the source preferences route, not a longer unknown path.
            val response = send(server, "GET", "/api/sources/a%2Fb/preferences", admin)
            assertEquals(409, response.statusCode())
            assertTrue(response.body().contains("\"code\":\"SOURCE_NOT_INSTALLED\""), response.body())
        }
    }

    @Test
    fun `respelled paths under a deployment prefix need the same credential`() {
        TestServer.start(directory, properties = mapOf("manga.base-path" to "/exemplo")).use { server ->
            val credentials = """{"username":"${TestSessions.ADMIN}","password":"${TestSessions.PASSWORD}"}"""
            assertEquals(200, send(server, "POST", "/exemplo/api/setup", body = credentials).statusCode())
            for (path in listOf("/exemplo//api/users", "//exemplo/api/users", "/%65xemplo/api/users", "/exemplo/%61pi/users")) {
                assertEquals(401, send(server, "GET", path).statusCode(), "GET $path without session")
            }
        }
    }

    /** The status line for [path] sent byte for byte, which `java.net.URI` would refuse to build. */
    private fun rawStatusLine(
        server: TestServer,
        path: String,
    ): String =
        Socket("127.0.0.1", server.port).use { socket ->
            socket.soTimeout = 30_000
            socket.getOutputStream().write("GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".toByteArray())
            socket.getInputStream().bufferedReader().readLine()
        }

    private fun send(
        server: TestServer,
        method: String,
        path: String,
        cookie: String? = null,
        body: String? = null,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI(server.base + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .apply { if (cookie != null) header("Cookie", cookie) }
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
}
