package app.mangahappiness.server.routes.proxies

import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

class ProxyApiTest {
    @TempDir
    lateinit var directory: Path

    private val http = HttpClient.newHttpClient()

    @Test
    fun `tests a proxy draft without changing proxy or release settings and rate limits attempts`() {
        val proxy = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val methods = java.util.concurrent.CopyOnWriteArrayList<String>()
        proxy.createContext("/") { call ->
            call.use {
                methods.add(it.requestMethod)
                it.sendResponseHeaders(204, -1)
            }
        }
        proxy.start()
        try {
            TestServer.start(directory, properties = mapOf("manga.runner-releases.api-base" to "http://127.0.0.1:9/")).use { app ->
                val admin = TestSessions.cookie(app)
                val path = "/api/settings/proxies"
                val listBefore = call(app, path, admin).body()
                val releaseBefore = TestJson.readTree(call(app, "/api/settings/runner/status", admin).body()).path("releases")
                val draft = """{"host":"127.0.0.1","port":${proxy.address.port}}"""
                repeat(10) {
                    val result = call(app, "$path/test", admin, "POST", draft)
                    assertEquals(200, result.statusCode(), result.body())
                    assertEquals("no-store", result.headers().firstValue("Cache-Control").orElse(""))
                    assertEquals("OK", TestJson.readTree(result.body()).path("status").asString())
                }
                assertEquals(429, call(app, "$path/test", admin, "POST", draft).statusCode())
                assertEquals(List(10) { "HEAD" }, methods.toList())
                assertEquals(listBefore, call(app, path, admin).body())
                assertEquals(
                    releaseBefore.toString(),
                    TestJson.readTree(call(app, "/api/settings/runner/status", admin).body()).path("releases").toString(),
                )
            }
        } finally {
            proxy.stop(0)
        }
    }

    @Test
    fun `only administrators edit proxies and answers exclude credentials`() {
        TestServer.start(directory).use { app ->
            val path = "/api/settings/proxies"
            val admin = TestSessions.cookie(app)
            val body =
                """{"listRevision":"0","proxies":[{"name":"Main","enabled":true,"address":"http://proxy.example:3128",""" +
                    """"allCategories":true,"credential":{"username":"private-user","password":"private-password"}}]}"""
            for (role in listOf("curator", "reader")) {
                val created = call(app, "/api/users", admin, "POST", """{"username":"$role","password":"role-password","role":"$role"}""")
                assertEquals(200, created.statusCode(), created.body())
                val cookie = TestSessions.signIn("${app.base}/api", "/auth/login", role, "role-password")
                assertEquals(403, call(app, path, cookie).statusCode())
                assertEquals(403, call(app, path, cookie, "PUT", body).statusCode())
                assertEquals(403, call(app, "/api/sources/example/proxy", cookie, "DELETE").statusCode())
            }
            val saved = call(app, path, admin, "PUT", body)
            assertEquals(200, saved.statusCode(), saved.body())
            assertEquals("no-store", saved.headers().firstValue("Cache-Control").orElse(""))
            assertFalse(saved.body().contains("private-user"))
            assertFalse(saved.body().contains("private-password"))
            assertTrue(
                TestJson
                    .readTree(saved.body())
                    .path("proxies")
                    .single()
                    .path("hasCredential")
                    .asBoolean(),
            )
            val stale = call(app, path, admin, "PUT", body)
            assertEquals(409, stale.statusCode(), stale.body())
            assertEquals("PROXY_STALE_REVISION", TestJson.readTree(stale.body()).path("code").asString())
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
