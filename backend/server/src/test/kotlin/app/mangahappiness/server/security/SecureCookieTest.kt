package app.mangahappiness.server.security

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

/** The session cookie is `Secure` whenever the visit is HTTPS, also when TLS ends at a local proxy. */
class SecureCookieTest {
    @TempDir lateinit var directory: Path

    private val http = HttpClient.newHttpClient()

    @Test
    fun `HTTPS ending at a local proxy marks the cookie secure`() {
        TestServer.start(directory).use { server ->
            TestSessions.cookie(server)
            val proxied = signIn(server, "https")
            assertEquals(200, proxied.statusCode())
            assertTrue(sessionCookie(proxied).contains("; Secure"), sessionCookie(proxied))
            val direct = signIn(server, null)
            assertEquals(200, direct.statusCode())
            assertFalse(sessionCookie(direct).contains("; Secure"), sessionCookie(direct))
            assertFalse(sessionCookie(signIn(server, "http")).contains("; Secure"))
        }
    }

    @Test
    fun `an https public address always marks the cookie secure`() {
        TestServer.start(directory, properties = mapOf("manga.public-url" to "https://manga.example.org")).use { server ->
            TestSessions.cookie(server)
            assertTrue(sessionCookie(signIn(server, null)).contains("; Secure"))
        }
    }

    @Test
    fun `the known-device cookie follows the deployment prefix`() {
        TestServer.start(directory, properties = mapOf("manga.base-path" to "/exemplo")).use { server ->
            val setup =
                http.send(
                    HttpRequest
                        .newBuilder(URI("${server.base}/exemplo/api/setup"))
                        .header("Content-Type", "application/json")
                        .POST(
                            HttpRequest.BodyPublishers.ofString(
                                """{"username":"${TestSessions.ADMIN}","password":"${TestSessions.PASSWORD}"}""",
                            ),
                        ).build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            val device = setup.headers().allValues("Set-Cookie").first { it.startsWith("${SessionCookies.DEVICE}=") }
            assertTrue(device.contains("; Path=/exemplo/"), device)
            assertTrue(device.contains("; HttpOnly") && device.contains("; SameSite=Strict"), device)
        }
    }

    private fun signIn(
        server: TestServer,
        forwardedProto: String?,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("${server.base}/api/auth/login"))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .apply { if (forwardedProto != null) header("X-Forwarded-Proto", forwardedProto) }
                .POST(HttpRequest.BodyPublishers.ofString("""{"username":"${TestSessions.ADMIN}","password":"${TestSessions.PASSWORD}"}"""))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun sessionCookie(response: HttpResponse<*>): String =
        response.headers().allValues("Set-Cookie").first { it.startsWith("${SessionCookies.NAME}=") }
}
