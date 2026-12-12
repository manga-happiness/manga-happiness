package app.mangahappiness.server.routes.preferences

import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

@Timeout(120)
class PreferencePageApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()
    private lateinit var kitsu: HttpServer

    @BeforeEach
    fun startKitsu() {
        // A local Kitsu: the password sign-in answers the token `good`, which belongs to account 77.
        kitsu = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        kitsu.createContext("/") { exchange ->
            val body =
                if (exchange.requestURI.path.endsWith("/token")) {
                    """{"access_token":"good","token_type":"bearer","expires_in":2592000,"refresh_token":"r"}"""
                } else {
                    """{"data":[{"id":"77","type":"users","attributes":{"name":"Ana"}}]}"""
                }
            val bytes = body.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/vnd.api+json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        kitsu.start()
    }

    @AfterEach
    fun stopKitsu() {
        kitsu.stop(0)
    }

    private fun start(properties: Map<String, String> = emptyMap()): TestServer =
        TestServer.start(
            directory,
            properties =
                mapOf(
                    "manga.trackers.kitsu.api-base" to "http://127.0.0.1:${kitsu.address.port}/api/edge",
                    "manga.trackers.kitsu.token-url" to "http://127.0.0.1:${kitsu.address.port}/api/oauth/token",
                ) + properties,
        )

    @Test
    fun `every role saves its own interface page and anonymous calls are refused`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val reader = signInAs(app, admin, "reader")
            val pages = listOf("interface", "library", "trackers", "api-keys")

            for (page in pages) assertEquals(401, app.call("/me/preferences/pages/$page", body = "{}").statusCode(), page)

            val saved = app.call("/me/preferences/pages/interface", reader, """{"language":"en-us","hideNsfw":false}""")
            assertEquals(200, saved.statusCode(), saved.body())
            assertEquals("en-us", TestJson.readTree(app.call("/me/language", reader).body()).path("language").asString())
            assertFalse(TestJson.readTree(app.call("/me/nsfw-preference", reader).body()).path("hideNsfw").asBoolean())
            assertTrue(TestJson.readTree(app.call("/me/nsfw-preference", admin).body()).path("hideNsfw").asBoolean())

            val refused = app.call("/me/preferences/pages/interface", reader, """{"language":"fr-fr","hideNsfw":true}""")
            assertTrue(refused.statusCode() in 400..499, refused.body())
            assertFalse(TestJson.readTree(app.call("/me/nsfw-preference", reader).body()).path("hideNsfw").asBoolean())
        }
    }

    @Test
    fun `a category of another account refuses the whole library page`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val reader = signInAs(app, admin, "reader")
            val own = id(app.call("/me/categories", reader, """{"name":"Lendo"}""", "POST"))
            val foreign = id(app.call("/me/categories", admin, """{"name":"Admin"}""", "POST"))
            val before = listOf("/me/library/preferences", "/me/library/default-categories").map { app.call(it, reader).body() }

            val refused = app.call("/me/preferences/pages/library", reader, """{"autoAdd":true,"defaultCategoryIds":["$own","$foreign"]}""")
            assertTrue(refused.statusCode() in 400..499, refused.body())
            assertEquals(before, listOf("/me/library/preferences", "/me/library/default-categories").map { app.call(it, reader).body() })

            val saved = app.call("/me/preferences/pages/library", reader, """{"autoAdd":true,"defaultCategoryIds":["$own"]}""")
            assertEquals(200, saved.statusCode(), saved.body())
            assertEquals("""{"autoAdd":true,"defaultCategoryIds":["$own"]}""", saved.body())
        }
    }

    @Test
    fun `a failed database write rolls the language change back`() {
        val properties = mapOf("manga.sqlite.migration-locations" to "classpath:db/migration,classpath:db/preference-write-failure")
        start(properties).use { app ->
            val admin = TestSessions.cookie(app)
            val before = app.call("/me/language", admin).body()

            val failed = app.call("/me/preferences/pages/interface", admin, """{"language":"en-us","hideNsfw":false}""")
            assertEquals(500, failed.statusCode(), failed.body())
            assertEquals(before, app.call("/me/language", admin).body())
        }
    }

    @Test
    fun `tracker options are saved together only for the owner's connections`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val reader = signInAs(app, admin, "reader")
            val signedIn = app.call("/me/trackers/kitsu/sign-in", reader, """{"username":"ana","password":"kitsu-password"}""", "POST")
            assertEquals(200, signedIn.statusCode(), signedIn.body())
            val connection = TestJson.readTree(app.call("/me/trackers", reader).body()).path("connections").path(0)
            val connectionId = connection.path("id").asString()
            val sendOnRead = connection.path("sendOnRead").asBoolean()
            val edit = """{"connections":[{"id":"$connectionId","sendOnRead":${!sendOnRead},"syncOnOpen":true}]}"""

            val saved = app.call("/me/preferences/pages/trackers", reader, edit)
            assertEquals(200, saved.statusCode(), saved.body())
            val stored = TestJson.readTree(app.call("/me/trackers", reader).body()).path("connections").path(0)
            assertEquals(!sendOnRead, stored.path("sendOnRead").asBoolean())
            assertTrue(stored.path("syncOnOpen").asBoolean())
            assertFalse(saved.body().contains("good"))

            val before = app.call("/me/trackers", reader).body()
            assertEquals(404, app.call("/me/preferences/pages/trackers", admin, edit).statusCode())
            val missing = """{"id":"missing","sendOnRead":true,"syncOnOpen":true}"""
            val unknown = """{"connections":[{"id":"$connectionId","sendOnRead":$sendOnRead,"syncOnOpen":false},$missing]}"""
            assertEquals(404, app.call("/me/preferences/pages/trackers", reader, unknown).statusCode())
            assertEquals(before, app.call("/me/trackers", reader).body())
        }
    }

    @Test
    fun `key scopes, OPDS options and the OPDS NSFW choice are saved in one request`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val reader = signInAs(app, admin, "reader")
            val first = key(app, reader, "Tablet")
            val second = key(app, reader, "Phone")
            val opds = """{"recordProgress":false,"markReadOnDownload":true,"titleState":false,"cbzMediaType":"legacy","automations":[]}"""
            val edit =
                """{"hideNsfwOpds":false,"keys":[{"id":"$first","scopes":["opds","reading"],"opds":$opds},{"id":"$second","scopes":[]}]}"""

            val saved = app.call("/me/preferences/pages/api-keys", reader, edit)
            assertEquals(200, saved.statusCode(), saved.body())
            assertFalse(saved.body().contains("secret"))
            val keys = TestJson.readTree(app.call("/me/reading-api-keys", reader).body())
            val byId = keys.associateBy { it.path("id").asString() }
            assertEquals(listOf("opds", "reading"), byId.getValue(first).path("scopes").map { it.asString() })
            assertEquals(
                "legacy",
                byId
                    .getValue(first)
                    .path("opds")
                    .path("cbzMediaType")
                    .asString(),
            )
            assertTrue(byId.getValue(second).path("scopes").isEmpty())
            assertFalse(TestJson.readTree(app.call("/me/nsfw-preference", reader).body()).path("hideNsfwOpds").asBoolean())

            val before = listOf("/me/reading-api-keys", "/me/nsfw-preference").map { app.call(it, reader).body() }
            val foreign = key(app, admin, "Admin")
            val mixed = """{"hideNsfwOpds":true,"keys":[{"id":"$second","scopes":["reading"]},{"id":"$foreign","scopes":[]}]}"""
            assertEquals(404, app.call("/me/preferences/pages/api-keys", reader, mixed).statusCode())
            val withoutScope = """{"hideNsfwOpds":true,"keys":[{"id":"$second","scopes":["reading"],"opds":$opds}]}"""
            assertEquals(400, app.call("/me/preferences/pages/api-keys", reader, withoutScope).statusCode())
            assertEquals(before, listOf("/me/reading-api-keys", "/me/nsfw-preference").map { app.call(it, reader).body() })
        }
    }

    private fun key(
        app: TestServer,
        cookie: String,
        name: String,
    ): String {
        val created = app.call("/me/reading-api-keys", cookie, """{"name":"$name","scopes":["reading"]}""", "POST")
        assertEquals(201, created.statusCode(), created.body())
        return TestJson
            .readTree(created.body())
            .path("key")
            .path("id")
            .asString()
    }

    private fun id(response: HttpResponse<String>): String {
        assertEquals(200, response.statusCode(), response.body())
        return TestJson.readTree(response.body()).path("id").asString()
    }

    private fun signInAs(
        app: TestServer,
        admin: String,
        role: String,
    ): String {
        val response = app.call("/users", admin, """{"username":"$role","password":"fixture-password","role":"$role"}""", "POST")
        assertEquals(200, response.statusCode(), response.body())
        return TestSessions.signIn(app.base + "/api", "/auth/login", role, "fixture-password")
    }

    private fun TestServer.call(
        path: String,
        cookie: String? = null,
        body: String? = null,
        method: String = if (body == null) "GET" else "PUT",
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI("$base/api$path")).timeout(Duration.ofSeconds(30))
        if (cookie != null) builder.header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }
}
