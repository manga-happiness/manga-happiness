package app.mangahappiness.server.security

import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import io.ktor.server.application.Application
import io.ktor.server.application.plugin
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.HttpMethodRouteSelector
import io.ktor.server.routing.PathSegmentConstantRouteSelector
import io.ktor.server.routing.PathSegmentParameterRouteSelector
import io.ktor.server.routing.PathSegmentTailcardRouteSelector
import io.ktor.server.routing.RoutingNode
import io.ktor.server.routing.RoutingRoot
import io.ktor.server.routing.get
import io.ktor.server.routing.getAllRoutes
import io.ktor.server.routing.routing
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

/**
 * Every route the server registers under `/api`, the desktop WebSocket included, declares its
 * minimum role and authentication in [RoutePolicy], and every rule there names a registered route.
 */
class RoutePolicyCoverageTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `every API route and WebSocket path declares a role`() {
        TestServer.start(directory).use { server ->
            val routes = apiRoutes(server.application)
            assertTrue(routes.size > 60)
            assertEquals(emptyList<String>(), undeclared(routes))
            assertTrue("GET ${RoutePolicy.DESKTOP_PATH}" in routes.map { "${it.first} ${it.second}" }, "the desktop WebSocket is routed")
            val registered = routes.map { (method, pattern) -> "$method ${RoutePolicy.normalize(pattern)}" }.toSet()
            val stale =
                RoutePolicy.rules
                    .map { "${it.method} ${RoutePolicy.normalize(it.pattern)}" }
                    .filterNot(registered::contains)
            assertEquals(emptyList<String>(), stale)
        }
    }

    @Test
    fun `under a deployment prefix every protected route still requires a credential`() {
        TestServer.start(directory, properties = mapOf("manga.base-path" to "/exemplo")).use { server ->
            val routes = apiRoutes(server.application, "/exemplo")
            assertTrue(routes.size > 60)
            assertEquals(emptyList<String>(), undeclared(routes))
            val http = HttpClient.newHttpClient()

            fun send(
                method: String,
                path: String,
                body: String? = null,
            ): HttpResponse<String> =
                http.send(
                    HttpRequest
                        .newBuilder(URI(server.base + path))
                        .timeout(Duration.ofSeconds(30))
                        .header("Content-Type", "application/json")
                        .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )

            val credentials = """{"username":"${TestSessions.ADMIN}","password":"${TestSessions.PASSWORD}"}"""
            assertEquals(200, send("POST", "/exemplo/api/setup", credentials).statusCode())
            val exposed =
                routes.flatMap { (method, pattern) ->
                    val path = pattern.replace(Regex("""\{[^}]*}"""), "x")
                    if (RoutePolicy.access(method, path) == RouteAccess.PUBLIC) return@flatMap emptyList()
                    spellings("/exemplo$path").mapNotNull { spelled ->
                        val status = send(method, spelled).statusCode()
                        "$method $spelled answered $status".takeIf { status != 401 }
                    }
                }
            assertEquals(emptyList<String>(), exposed)
        }
    }

    @Test
    fun `every spelling of a protected route still requires a credential`() {
        TestServer.start(directory).use { server ->
            val http = HttpClient.newHttpClient()
            TestSessions.signIn("${server.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val exposed =
                apiRoutes(server.application).flatMap { (method, pattern) ->
                    val path = pattern.replace(Regex("""\{[^}]*}"""), "x")
                    if (RoutePolicy.access(method, path) == RouteAccess.PUBLIC) return@flatMap emptyList()
                    spellings(path).mapNotNull { spelled ->
                        val status =
                            http
                                .send(
                                    HttpRequest
                                        .newBuilder(URI(server.base + spelled))
                                        .timeout(Duration.ofSeconds(30))
                                        .header("Content-Type", "application/json")
                                        .method(method, HttpRequest.BodyPublishers.noBody())
                                        .build(),
                                    HttpResponse.BodyHandlers.discarding(),
                                ).statusCode()
                        "$method $spelled answered $status".takeIf { status != 401 }
                    }
                }
            assertEquals(emptyList<String>(), exposed)
        }
    }

    @Test
    fun `a route without a policy is reported`() {
        val server =
            embeddedServer(CIO, port = 0, host = "127.0.0.1") {
                routing {
                    get("/api/health") {}
                    get("/api/new-route/{id}") {}
                    get("/not-api") {}
                }
            }.start(wait = false)
        try {
            assertEquals(listOf("GET /api/new-route/{id}"), undeclared(apiRoutes(server.application)))
        } finally {
            server.stop(0, 0)
        }
    }

    @Test
    fun `the policy resolves access and authentication by the most specific rule`() {
        assertFalse(RoutePolicy.declares("GET", "/api/new-route"))
        assertNull(RoutePolicy.access("GET", "/api/new-route"))
        assertEquals(RouteAccess.ADMIN, RoutePolicy.access("GET", "//api/users"))
        assertEquals(RouteAccess.ADMIN, RoutePolicy.access("GET", "/%61pi/%75sers"))
        assertNull(RoutePolicy.access("GET", "/api/users/"))
        assertEquals(RouteAccess.READER, RoutePolicy.access("GET", "/api/library/resolve"))
        assertEquals(RouteAccess.CURATOR, RoutePolicy.access("GET", "/api/interventions/abc/desktop"))
        assertEquals(RouteAccess.ADMIN, RoutePolicy.access("PUT", "/api/sources/a%2Fb/preferences"))
        assertEquals(RouteAccess.CURATOR, RoutePolicy.access("GET", "/api/sources/a%2Fb/preferences"))
        assertThrows<IllegalStateException> { check(RoutePolicy.declares("PATCH", "/api/users/{id}")) }
        // Only the reading API consumption routes accept a key; its public documentation needs nothing.
        val documentation = setOf("/api/reading/v1/openapi.json", "/api/reading/v1/docs", "/api/reading/v1/docs/{version}/{asset}")
        assertTrue(
            RoutePolicy.rules.all {
                (it.authentication == RouteAuthentication.API_KEY) ==
                    (it.pattern.startsWith("/api/reading/") && it.pattern !in documentation)
            },
        )
        assertTrue(RoutePolicy.rules.filter { it.pattern in documentation }.all { it.access == RouteAccess.PUBLIC })
        assertEquals(RouteAuthentication.API_KEY, RoutePolicy.authentication("GET", "/api/reading/v1/chapters/c1/pages/p1"))
        assertEquals(RouteAuthentication.API_KEY, RoutePolicy.authentication("HEAD", "/api/reading/v1/manga"))
        assertNull(RoutePolicy.authentication("POST", "/api/reading/v1/manga"))
        assertEquals(RouteAuthentication.SESSION, RoutePolicy.authentication("POST", "/api/me/reading-api-keys"))
        assertEquals(RouteAuthentication.SESSION, RoutePolicy.authentication("PATCH", "/api/me/reading-api-keys/abc"))
        assertEquals(RouteAuthentication.SESSION, RoutePolicy.authentication("DELETE", "/api/me/reading-api-keys/abc"))
        assertNull(RoutePolicy.authentication("GET", "/api/new-route"))
    }

    /**
     * The canonical [path] and the spellings routing reads as the same route: a repeated slash before
     * each segment and each literal segment with its first letter percent-encoded.
     */
    private fun spellings(path: String): List<String> {
        val segments = path.removePrefix("/").split('/')
        val doubled = segments.indices.map { index -> "/" + segments.mapIndexed { i, s -> if (i == index) "/$s" else s }.joinToString("/") }
        val encoded =
            segments.indices
                .filter { segments[it].firstOrNull()?.isLetter() == true && segments[it] != "x" }
                .map { index ->
                    "/" +
                        segments
                            .mapIndexed { i, s -> if (i == index) "%" + "%02X".format(s[0].code) + s.substring(1) else s }
                            .joinToString("/")
                }
        return listOf(path) + doubled + encoded
    }

    private fun undeclared(routes: List<Pair<String, String>>): List<String> =
        routes.filterNot { (method, pattern) -> RoutePolicy.declares(method, pattern) }.map { (method, pattern) -> "$method $pattern" }

    /**
     * Method and path pattern of every registered route whose path, below the deployment [prefix],
     * starts with `/api/`; the pattern is given without the prefix, as [RoutePolicy] declares it.
     */
    private fun apiRoutes(
        application: Application,
        prefix: String = "",
    ): List<Pair<String, String>> =
        application
            .plugin(RoutingRoot)
            .getAllRoutes()
            .mapNotNull(::declaration)
            .mapNotNull { (method, pattern) -> if (pattern.startsWith("$prefix/")) method to pattern.removePrefix(prefix) else null }
            .filter { it.second.startsWith("/api/") }
            .distinct()

    private fun declaration(route: RoutingNode): Pair<String, String>? {
        var method: String? = null
        val segments = ArrayDeque<String>()
        var node: RoutingNode? = route
        while (node != null) {
            when (val selector = node.selector) {
                is HttpMethodRouteSelector -> method = method ?: selector.method.value
                is PathSegmentConstantRouteSelector -> segments.addFirst(selector.value)
                is PathSegmentParameterRouteSelector -> segments.addFirst("{${selector.name}}")
                is PathSegmentTailcardRouteSelector -> segments.addFirst("{...}")
                else -> Unit
            }
            node = node.parent
        }
        return method?.let { it to "/" + segments.joinToString("/") }
    }
}
