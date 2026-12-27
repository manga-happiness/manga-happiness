package app.mangahappiness.server.routes.account

import app.mangahappiness.domain.services.SecondFactorBusinessService
import app.mangahappiness.server.security.SessionCookies
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

/** Known devices, active sessions and the two-step sign-in through the HTTP API. */
class AccountSecurityRoutesTest {
    @TempDir lateinit var directory: Path

    private val http = HttpClient.newHttpClient()

    private fun send(
        server: TestServer,
        method: String,
        path: String,
        cookies: List<String> = emptyList(),
        body: String? = null,
        agent: String? = null,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI(server.base + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .apply { if (cookies.isNotEmpty()) header("Cookie", cookies.joinToString("; ")) }
                .apply { if (agent != null) header("User-Agent", agent) }
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun cookie(
        response: HttpResponse<*>,
        name: String,
    ): String? =
        response
            .headers()
            .allValues("Set-Cookie")
            .firstOrNull { it.startsWith("$name=") }
            ?.substringBefore(';')
            ?.takeIf { it.length > name.length + 1 }

    private fun json(response: HttpResponse<String>): JsonObject = Json.parseToJsonElement(response.body()).jsonObject

    private fun login(
        server: TestServer,
        password: String = TestSessions.PASSWORD,
        cookies: List<String> = emptyList(),
        agent: String? = null,
    ) = send(server, "POST", "/api/auth/login", cookies, """{"username":"${TestSessions.ADMIN}","password":"$password"}""", agent)

    private fun code(secret: String): String =
        SecondFactorBusinessService.code(
            SecondFactorBusinessService.fromBase32(secret),
            SecondFactorBusinessService.step(System.currentTimeMillis()),
        )

    @Test
    fun `the owner signs in from a known device while the account is locked`() {
        TestServer.start(directory).use { server ->
            TestSessions.cookie(server)
            val first = login(server)
            assertEquals(200, first.statusCode())
            val device = checkNotNull(cookie(first, SessionCookies.DEVICE))
            assertTrue(
                first
                    .headers()
                    .allValues("Set-Cookie")
                    .first { it.startsWith(SessionCookies.DEVICE) }
                    .contains("Max-Age=34560000"),
            )
            repeat(5) { assertEquals(401, login(server, "wrong").statusCode()) }
            assertEquals(429, login(server).statusCode())
            val known = login(server, cookies = listOf(device))
            assertEquals(200, known.statusCode(), known.body())
        }
    }

    @Test
    fun `users list and end their own sessions`() {
        TestServer.start(directory).use { server ->
            TestSessions.cookie(server)
            val laptop = TestSessions.sessionCookie(login(server, agent = "Firefox on Linux"))
            val phone = TestSessions.sessionCookie(login(server, agent = "Chrome on Android"))
            val listed = send(server, "GET", "/api/me/sessions", listOf(laptop))
            assertEquals(200, listed.statusCode())
            assertEquals("no-store", listed.headers().firstValue("Cache-Control").orElse(""))
            assertFalse(listed.body().contains(laptop.substringAfter('=')), "a token in the list")
            val sessions = Json.parseToJsonElement(listed.body()).jsonArray.map { it.jsonObject }
            assertEquals(1, sessions.count { it["current"]!!.jsonPrimitive.boolean })
            assertEquals("Firefox on Linux", sessions.single { it["current"]!!.jsonPrimitive.boolean }["userAgent"]!!.jsonPrimitive.content)
            val phoneId = sessions.single { it["userAgent"]?.jsonPrimitive?.content == "Chrome on Android" }["id"]!!.jsonPrimitive.content
            assertEquals(204, send(server, "DELETE", "/api/me/sessions/$phoneId", listOf(laptop)).statusCode())
            assertEquals(401, send(server, "GET", "/api/me", listOf(phone)).statusCode())
            assertEquals(404, send(server, "DELETE", "/api/me/sessions/$phoneId", listOf(laptop)).statusCode())
            assertEquals(204, send(server, "POST", "/api/me/sessions/end-others", listOf(laptop)).statusCode())
            assertEquals(401, send(server, "GET", "/api/me", listOf(TestSessions.cookie(server))).statusCode())
            assertEquals(200, send(server, "GET", "/api/me", listOf(laptop)).statusCode())
        }
    }

    @Test
    fun `sign-in takes two steps once the second factor is on`() {
        TestServer.start(directory).use { server ->
            TestSessions.cookie(server)
            val owner = TestSessions.sessionCookie(login(server))
            val password = """{"currentPassword":"${TestSessions.PASSWORD}"}"""
            assertEquals(
                422,
                send(server, "POST", "/api/me/second-factor/setup", listOf(owner), """{"currentPassword":"wrong"}""").statusCode(),
            )
            val setup = send(server, "POST", "/api/me/second-factor/setup", listOf(owner), password)
            assertEquals(200, setup.statusCode(), setup.body())
            assertEquals("no-store", setup.headers().firstValue("Cache-Control").orElse(""))
            val secret = json(setup)["secret"]!!.jsonPrimitive.content
            assertTrue(json(setup)["uri"]!!.jsonPrimitive.content.startsWith("otpauth://totp/"))
            val confirmed = send(server, "POST", "/api/me/second-factor/confirm", listOf(owner), """{"code":"${code(secret)}"}""")
            assertEquals(200, confirmed.statusCode(), confirmed.body())
            val codes = json(confirmed)["codes"]!!.jsonArray.map { it.jsonPrimitive.content }
            assertEquals(10, codes.size)
            assertTrue(json(send(server, "GET", "/api/me/second-factor", listOf(owner)))["active"]!!.jsonPrimitive.boolean)
            val users = send(server, "GET", "/api/users", listOf(owner))
            assertTrue(users.body().contains("\"secondFactor\":true"), users.body())
            assertFalse(users.body().contains(secret))

            // The wrong password never reveals the code step.
            assertEquals("INVALID_CREDENTIALS", json(login(server, "wrong"))["code"]!!.jsonPrimitive.content)
            val step = login(server)
            assertEquals(200, step.statusCode())
            assertEquals("second-factor", json(step)["step"]!!.jsonPrimitive.content)
            assertEquals(null, cookie(step, SessionCookies.NAME))
            val challenge = checkNotNull(cookie(step, SessionCookies.CHALLENGE))
            val wrong = send(server, "POST", "/api/auth/login/second-factor", listOf(challenge), """{"code":"000000"}""")
            assertEquals(422, wrong.statusCode())
            assertEquals("INVALID_SECOND_FACTOR", json(wrong)["code"]!!.jsonPrimitive.content)
            val recovered = send(server, "POST", "/api/auth/login/second-factor", listOf(challenge), """{"recoveryCode":"${codes[0]}"}""")
            assertEquals(200, recovered.statusCode(), recovered.body())
            assertEquals(9, json(recovered)["recoveryCodesLeft"]!!.jsonPrimitive.int)
            val session = TestSessions.sessionCookie(recovered)
            assertEquals(200, send(server, "GET", "/api/me", listOf(session)).statusCode())
            // The step is used once.
            assertEquals(
                401,
                send(server, "POST", "/api/auth/login/second-factor", listOf(challenge), """{"recoveryCode":"${codes[1]}"}""").statusCode(),
            )

            val disabled =
                send(
                    server,
                    "POST",
                    "/api/me/second-factor/disable",
                    listOf(session),
                    """{"currentPassword":"${TestSessions.PASSWORD}","recoveryCode":"${codes[1]}"}""",
                )
            assertEquals(204, disabled.statusCode(), disabled.body())
            assertNotNull(cookie(login(server), SessionCookies.NAME))
        }
    }

    @Test
    fun `an administrator turns off another account's second factor`() {
        TestServer.start(directory).use { server ->
            val admin = TestSessions.cookie(server)
            val created =
                send(server, "POST", "/api/users", listOf(admin), """{"username":"bia","password":"bia-password","role":"curator"}""")
            val bia = json(created)["id"]!!.jsonPrimitive.content
            val biaSession = TestSessions.signIn("${server.base}/api", "/auth/login", "bia", "bia-password")
            val setup = send(server, "POST", "/api/me/second-factor/setup", listOf(biaSession), """{"currentPassword":"bia-password"}""")
            val secret = json(setup)["secret"]!!.jsonPrimitive.content
            assertEquals(
                200,
                send(server, "POST", "/api/me/second-factor/confirm", listOf(biaSession), """{"code":"${code(secret)}"}""").statusCode(),
            )
            assertEquals(403, send(server, "DELETE", "/api/users/$bia/second-factor", listOf(biaSession)).statusCode())
            assertEquals(204, send(server, "DELETE", "/api/users/$bia/second-factor", listOf(admin)).statusCode())
            assertEquals(401, send(server, "GET", "/api/me", listOf(biaSession)).statusCode())
            assertNotNull(TestSessions.signIn("${server.base}/api", "/auth/login", "bia", "bia-password"))
        }
    }
}
