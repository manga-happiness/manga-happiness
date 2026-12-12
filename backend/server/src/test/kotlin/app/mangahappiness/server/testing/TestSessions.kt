package app.mangahappiness.server.testing

import app.mangahappiness.server.security.SessionCookies
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Collections
import java.util.WeakHashMap

/**
 * Signs API tests in as the administrator of the business volume under test: the first call on a
 * fresh volume completes the setup, later calls (a reopened volume) sign in. The cookie header is
 * kept per running server, never per port: the OS hands a closed server's port to a later one, which
 * must not inherit its cookie (and skip its own setup). Tests never use a cookie store.
 */
internal object TestSessions {
    const val ADMIN = "admin"
    const val PASSWORD = "admin-password"
    private val http = HttpClient.newHttpClient()
    private val cookies: MutableMap<TestServer, String> = Collections.synchronizedMap(WeakHashMap())

    fun cookie(server: TestServer): String =
        cookies.computeIfAbsent(server) {
            val base = "http://127.0.0.1:${server.port}/api"
            val required = http.send(HttpRequest.newBuilder(URI("$base/setup")).GET().build(), HttpResponse.BodyHandlers.ofString())
            signIn(base, if (required.body().contains("\"required\":true")) "/setup" else "/auth/login", ADMIN, PASSWORD)
        }

    /** Signs [username] in and returns its `Cookie` header value. */
    fun signIn(
        base: String,
        path: String,
        username: String,
        password: String,
    ): String {
        val response =
            http.send(
                HttpRequest
                    .newBuilder(URI(base + path))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("""{"username":"$username","password":"$password"}"""))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )
        check(response.statusCode() == 200) { "Sign-in failed: ${response.statusCode()} ${response.body()}" }
        return sessionCookie(response)
    }

    fun sessionCookie(response: HttpResponse<*>): String =
        response
            .headers()
            .allValues("Set-Cookie")
            .first { it.startsWith("${SessionCookies.NAME}=") }
            .substringBefore(';')
}
