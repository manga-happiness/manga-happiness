package app.mangahappiness.server.routes.settings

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
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

@Timeout(120)
class SettingsPageApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()

    @Test
    fun `all aggregate writes require an administrator`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val curator = signInAs(app, admin, "curator")
            val reader = signInAs(app, admin, "reader")
            val pages = listOf("library", "chapter-updates", "downloads", "catalog", "runner", "integrations", "backup")

            for (page in pages) {
                val path = "/settings/pages/$page"
                assertEquals(401, app.call(path, body = "{}").statusCode(), page)
                assertEquals(403, app.call(path, curator, "{}").statusCode(), page)
                assertEquals(403, app.call(path, reader, "{}").statusCode(), page)
            }
        }
    }

    @Test
    fun `the runner page saves a new solver placed before the ones already saved`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val path = "/settings/pages/runner"
            val scopes = """"service":"FLARESOLVERR","scopes":["CHALLENGES","PAGES"]"""
            val flareSolverr = """"name":"FlareSolverr","url":"http://flaresolverr:8191","enabled":true,"timeoutSeconds":60,$scopes"""
            val trawl = """"name":"Trawl","url":"http://trawl:8191","enabled":true,"timeoutSeconds":60,$scopes"""

            fun page(vararg solvers: String) =
                """{"runner":{"idleMinutes":10,"recycleMegabytes":null,"workers":1,"solverIdleMinutes":5,""" +
                    """"solvers":[${solvers.joinToString(",") { "{$it}" }}],"imageOverflowEnabled":true,""" +
                    """"imageOverflowQuotaMegabytes":512,"stalledClientSeconds":60,"updatePolicy":"NOTIFY",""" +
                    """"onlineImagesPerReading":4},"solver":{"maxConcurrent":1}}"""

            val first = app.call(path, admin, page(""""id":null,$flareSolverr"""))
            assertEquals(200, first.statusCode(), first.body())
            val id =
                TestJson
                    .readTree(first.body())
                    .path("runner")
                    .path("solvers")
                    .single()
                    .path("id")
                    .asString()

            val moved = app.call(path, admin, page(""""id":null,$trawl""", """"id":"$id",$flareSolverr"""))
            assertEquals(200, moved.statusCode(), moved.body())
            val solvers = TestJson.readTree(app.call("/settings/runner", admin).body()).path("solvers")
            assertEquals(listOf("Trawl", "FlareSolverr"), solvers.map { it.path("name").asString() })
            assertEquals(id, solvers.last().path("id").asString())
        }
    }

    @Test
    fun `downloads saves several sections and rolls every write back if the import limit is invalid`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val path = "/settings/pages/downloads"
            val saved = app.call(path, admin, downloadSettings(3, 5, 250))

            assertEquals(200, saved.statusCode(), saved.body())
            val value = TestJson.readTree(saved.body())
            assertEquals(3, value.path("output").path("maxSources").asInt())
            assertEquals(5, value.path("readahead").path("count").asInt())
            assertEquals(250, value.path("imports").path("maxFiles").asInt())

            val sections = listOf("/settings", "/automation/downloads", "/automation/readahead", "/automation/removal", "/settings/imports")
            val before = sections.map { app.call(it, admin).body() }
            val refused = app.call(path, admin, downloadSettings(4, 10, 0))

            assertTrue(refused.statusCode() in 400..499, refused.body())
            assertEquals(before, sections.map { app.call(it, admin).body() })
        }
    }

    @Test
    fun `a failed database write rolls valid changes to other sections back`() {
        val properties = mapOf("manga.sqlite.migration-locations" to "classpath:db/migration,classpath:db/settings-write-failure")

        TestServer.start(directory, properties = properties).use { app ->
            val admin = TestSessions.cookie(app)
            val category = app.call("/categories", admin, """{"name":"Saved together"}""", "POST")
            assertEquals(200, category.statusCode(), category.body())
            val id = TestJson.readTree(category.body()).path("id").asString()
            val categories = app.call("/automation/default-categories", admin).body()
            val nsfw = app.call("/settings/work-nsfw", admin).body()

            val failed = app.call("/settings/pages/library", admin, librarySettings(id, false))
            assertEquals(500, failed.statusCode(), failed.body())
            assertEquals(categories, app.call("/automation/default-categories", admin).body())
            assertEquals(nsfw, app.call("/settings/work-nsfw", admin).body())

            val saved = app.call("/settings/pages/library", admin, librarySettings(id, true))
            assertEquals(200, saved.statusCode(), saved.body())
            assertTrue(app.call("/automation/default-categories", admin).body().contains(id))
        }
    }

    @Test
    fun `a backup password and schedule can be enabled together without disclosing the password`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val path = "/settings/pages/backup"
            val initial = app.call("/backups", admin).body()
            val refused = app.call(path, admin, schedule(0, "REPLACE", "invalid-schedule-secret"))

            assertTrue(refused.statusCode() in 400..499, refused.body())
            assertEquals(initial, app.call("/backups", admin).body())
            val saved = app.call(path, admin, schedule(3, "REPLACE", "fixture-automatic-password"))

            assertEquals(200, saved.statusCode(), saved.body())
            assertTrue(saved.body().contains("\"passwordSet\":true"), saved.body())
            assertFalse(saved.body().contains("fixture-automatic-password"))
            assertEquals(200, app.call(path, admin, schedule(4, "KEEP", null)).statusCode())
            val unsaved = app.call(path, admin, schedule(5, "REMOVE", null))
            assertTrue(unsaved.statusCode() in 400..499, unsaved.body())
            assertTrue(app.call("/backups", admin).body().contains("\"passwordSet\":true"))
        }
    }

    @Test
    fun `the catalog page saves the repository refresh and whether it updates the installed sources`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val path = "/settings/pages/catalog"
            val body = { hours: Int, update: Boolean ->
                """{"cache":{"searchTtlMinutes":30,"detailsTtlMinutes":30},"repositories":{"intervalHours":$hours,"updateSources":$update}}"""
            }
            val initial = TestJson.readTree(app.call("/automation/repositories", admin).body())
            assertEquals(24, initial.path("intervalHours").asInt())
            assertTrue(initial.path("updateSources").asBoolean())

            val saved = app.call(path, admin, body(48, false))
            assertEquals(200, saved.statusCode(), saved.body())
            val repositories = TestJson.readTree(saved.body()).path("repositories")
            assertEquals(48, repositories.path("intervalHours").asInt())
            assertFalse(repositories.path("updateSources").asBoolean())

            val refused = app.call(path, admin, body(5, true))
            assertTrue(refused.statusCode() in 400..499, refused.body())
            assertFalse(TestJson.readTree(app.call("/automation/repositories", admin).body()).path("updateSources").asBoolean())
        }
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

    private fun librarySettings(
        category: String,
        propagate: Boolean,
    ) = """{"categories":{"categoryIds":["$category"]},"nsfw":{"propagateSourceNsfw":$propagate}}"""

    private fun downloadSettings(
        sources: Int,
        count: Int,
        files: Int,
    ): String =
        """
        {
          "output":{"maxSources":$sources,"maxPages":4,"splitTargetHeightPx":4096,"saveAsCbz":true,"splitTallImages":true},
          "downloads":{"downloadNew":true,"skipDuplicates":true},
          "readahead":{"count":$count,"includeOnline":false,"skipRead":true,"rule":{"include":[],"exclude":[]}},
          "removal":{"afterMarkedRead":false,"afterReading":"DISABLED","offset":0,"trackerMayRemove":false,"removeUnavailable":false},
          "imports":{"maxFileBytes":1073741824,"maxSessionBytes":2147483648,"maxFiles":$files}
        }
        """.trimIndent()

    private fun schedule(
        retention: Int,
        mode: String,
        password: String?,
    ): String {
        val value = password?.let { "\"$it\"" } ?: "null"

        return """
            {
              "schedule":{"groups":["users"],"intervalHours":24,"usePassword":true,"enabled":true,"retention":$retention},
              "password":{"mode":"$mode","value":$value}
            }
            """.trimIndent()
    }
}
