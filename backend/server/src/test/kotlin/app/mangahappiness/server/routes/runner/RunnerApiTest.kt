package app.mangahappiness.server.routes.runner

import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.RunnerFixture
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
class RunnerApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()

    /** Every runner answer, to check that the launch command never leaves the server. */
    private val bodies = mutableListOf<String>()

    private fun TestServer.call(
        path: String,
        method: String = "GET",
        body: String? = null,
        cookie: String = TestSessions.cookie(this),
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI(base + path)).timeout(Duration.ofSeconds(60)).header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString()).also { bodies += it.body() }
    }

    private fun HttpResponse<String>.tree(): JsonNode = TestJson.readTree(body())

    private fun settings(
        workers: Int,
        policy: String = "NOTIFY",
        solvers: String = SOLVERS,
        onlineImages: Int = 10,
    ) = """{"idleMinutes":15,"recycleMegabytes":768,"workers":$workers,"solverIdleMinutes":3,""" +
        """"solvers":$solvers,""" +
        """"imageOverflowEnabled":false,"imageOverflowQuotaMegabytes":256,"stalledClientSeconds":45,"updatePolicy":"$policy",""" +
        """"onlineImagesPerReading":$onlineImages}"""

    @Test
    fun `administrators read and save runner settings with localized validation codes`() {
        TestServer.start(directory).use { app ->
            val defaults = app.call("/api/settings/runner")
            assertEquals(200, defaults.statusCode())
            assertTrue(
                defaults
                    .headers()
                    .firstValue("Cache-Control")
                    .orElse("")
                    .contains("no-store"),
            )
            val processors = Runtime.getRuntime().availableProcessors()
            with(defaults.tree()) {
                assertEquals(10, path("idleMinutes").asInt())
                assertEquals(2, path("workers").asInt())
                assertEquals(minOf(2, processors), path("workersInUse").asInt())
                assertEquals(processors, path("maxWorkers").asInt())
                assertEquals("NOTIFY", path("updatePolicy").asString())
                assertTrue(path("imageOverflowEnabled").asBoolean())
                assertEquals(4, path("onlineImagesPerReading").asInt())
            }

            val zero = app.call("/api/settings/runner", "PUT", settings(0))
            assertEquals(400, zero.statusCode())
            assertEquals("INVALID_RUNNER_WORKERS", zero.tree().path("code").asString())
            val above = app.call("/api/settings/runner", "PUT", settings(processors + 1))
            assertEquals(400, above.statusCode())
            assertEquals("RUNNER_WORKERS_ABOVE_MAX", above.tree().path("code").asString())
            val url = app.call("/api/settings/runner", "PUT", settings(1, solvers = SOLVERS.replace("http://trawl:8191", "ftp://trawl")))
            assertEquals(400, url.statusCode())
            assertEquals("INVALID_SOLVER_URL", url.tree().path("code").asString())
            assertEquals(1, url.tree().path("item").asInt(), "the position of the refused solver")
            val omitted = app.call("/api/settings/runner", "PUT", settings(1).replace(""""solvers":$SOLVERS,""", ""))
            assertEquals(400, omitted.statusCode(), "an omitted list never erases the saved solvers")
            val scopes = """"scopes":["SITE_CHECKS","CHALLENGES"]"""
            for (refused in listOf(
                scopes to """"scopes":[]""",
                scopes to """"scopes":["PAGES"]""",
                ",$scopes" to "",
                """"service":"TRAWL"""" to """"service":"FLARESOLVERR"""",
            )) {
                val answer = app.call("/api/settings/runner", "PUT", settings(1, solvers = SOLVERS.replace(refused.first, refused.second)))
                assertEquals(400, answer.statusCode(), refused.toString())
                assertEquals("INVALID_SOLVER_SCOPE", answer.tree().path("code").asString(), refused.toString())
                assertEquals(1, answer.tree().path("item").asInt(), refused.toString())
            }
            for (unknown in listOf("TRAWL" to "OTHER", "SITE_CHECKS" to "EVERYTHING")) {
                val answer = app.call("/api/settings/runner", "PUT", settings(1, solvers = SOLVERS.replace(unknown.first, unknown.second)))
                assertEquals(400, answer.statusCode(), unknown.toString())
            }
            assertTrue(
                app
                    .call("/api/settings/runner")
                    .tree()
                    .path("solvers")
                    .isEmpty(),
                "nothing of a refused page is saved",
            )
            val policy = app.call("/api/settings/runner", "PUT", settings(1, policy = "SOMETIMES"))
            assertEquals(400, policy.statusCode())
            for (count in listOf(0, 11)) {
                val images = app.call("/api/settings/runner", "PUT", settings(1, onlineImages = count))
                assertEquals(400, images.statusCode())
                assertEquals("INVALID_ONLINE_IMAGES_PER_READING", images.tree().path("code").asString())
            }
            assertEquals(
                4,
                app
                    .call("/api/settings/runner")
                    .tree()
                    .path("onlineImagesPerReading")
                    .asInt(),
                "the previous value is kept",
            )
            assertEquals(
                2,
                app
                    .call("/api/settings/runner")
                    .tree()
                    .path("workers")
                    .asInt(),
                "the previous value is kept",
            )

            val saved = app.call("/api/settings/runner", "PUT", settings(1, policy = "OFF"))
            assertEquals(200, saved.statusCode(), saved.body())
            with(app.call("/api/settings/runner").tree()) {
                assertEquals(15, path("idleMinutes").asInt())
                assertEquals(768, path("recycleMegabytes").asInt())
                assertEquals(1, path("workers").asInt())
                assertEquals(3, path("solverIdleMinutes").asInt())
                assertEquals(listOf("FlareSolverr", "trawl"), path("solvers").map { it.path("name").asString() })
                assertEquals(listOf(true, false), path("solvers").map { it.path("enabled").asBoolean() })
                assertEquals(listOf(90, 60), path("solvers").map { it.path("timeoutSeconds").asInt() })
                assertEquals(listOf("FLARESOLVERR", "TRAWL"), path("solvers").map { it.path("service").asString() })
                assertEquals(
                    listOf(listOf("CHALLENGES", "PAGES"), listOf("CHALLENGES", "SITE_CHECKS")),
                    path("solvers").map { solver -> solver.path("scopes").map { it.asString() } },
                )
                assertTrue(path("solvers").all { it.path("id").asString().isNotBlank() })
                assertTrue(path("browserUserAgent").asString().contains("Chrome/"))
                assertFalse(path("imageOverflowEnabled").asBoolean())
                assertEquals(256, path("imageOverflowQuotaMegabytes").asInt())
                assertEquals(45, path("stalledClientSeconds").asInt())
                assertEquals("OFF", path("updatePolicy").asString())
                assertEquals(10, path("onlineImagesPerReading").asInt())
            }
            // The saved values reach the supervisor, solver and image buffers.
            val tunables = app.components.sources.runnerTunables
            Thread.sleep(2_100)
            assertEquals(Duration.ofMinutes(15), tunables.process().idlePeriod)
            assertEquals(768L * 1024 * 1024, tunables.process().recycleRssBytes)
            assertEquals(listOf("http://flaresolverr:8191/v1", "http://trawl:8191"), tunables.solver().solvers.map { it.url })
            assertFalse(tunables.imageBuffers().overflowEnabled)
            assertEquals(Duration.ofSeconds(45), tunables.imageBuffers().stalledClientTimeout)
        }
    }

    @Test
    fun `status, restart and releases are admin only and never expose the launch command`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val created =
                app.call("/api/users", "POST", """{"username":"curador","password":"curador-password","role":"curator"}""", admin)
            assertEquals(200, created.statusCode(), created.body())
            val curator = TestSessions.signIn("${app.base}/api", "/auth/login", "curador", "curador-password")

            val status = app.call("/api/settings/runner/status")
            assertEquals(200, status.statusCode(), status.body())
            assertEquals(
                "STOPPED",
                status
                    .tree()
                    .path("process")
                    .path("state")
                    .asString(),
            )
            assertEquals(
                "RUNNER_RELEASES_DEVELOPMENT",
                status
                    .tree()
                    .path("releases")
                    .path("unavailable")
                    .asString(),
            )
            assertEquals(
                0,
                app
                    .call("/api/settings/runner/restart")
                    .tree()
                    .path("operations")
                    .asInt(),
            )

            val forbidden = app.call("/api/settings/runner/restart", "POST", cookie = curator)
            assertEquals(403, forbidden.statusCode())
            for ((path, method) in listOf(
                "/api/settings/runner" to "GET",
                "/api/settings/runner/status" to "GET",
                "/api/settings/runner/releases/check" to "POST",
                "/api/settings/runner/releases/bundled" to "POST",
            )) {
                assertEquals(403, app.call(path, method, if (method == "POST") "{}" else null, curator).statusCode(), path)
            }
            assertEquals(403, app.call("/api/settings/runner", "PUT", settings(1), curator).statusCode())

            val restarted = app.call("/api/settings/runner/restart", "POST")
            assertEquals(200, restarted.statusCode(), restarted.body())
            assertEquals(0, restarted.tree().path("operations").asInt())

            val check = app.call("/api/settings/runner/releases/check", "POST")
            assertEquals(409, check.statusCode())
            assertEquals("RUNNER_RELEASES_DEVELOPMENT", check.tree().path("code").asString())
            assertEquals(409, app.call("/api/settings/runner/releases/install", "POST", """{"version":"0.2.0"}""").statusCode())
            assertEquals(409, app.call("/api/settings/runner/releases/bundled", "POST").statusCode())

            // MANGA_RUNNER_COMMAND (here the runner fixture command) never appears in any answer.
            val command = RunnerFixture.properties(directory).getValue("manga.runner-command")
            val fragments =
                listOf("kotlin-runner.mjs", "composition/main.js", "manga-runner-launcher", "runner-command", "MANGA_RUNNER_COMMAND")
            for (body in bodies) {
                assertFalse(body.contains(command), body)
                fragments.forEach { assertFalse(body.contains(it), "$it in $body") }
                assertFalse(body.contains("\"command\""), body)
            }
        }
    }

    private companion object {
        const val SOLVERS =
            """[{"name":"FlareSolverr","url":"http://flaresolverr:8191/v1","timeoutSeconds":90,""" +
                """"service":"FLARESOLVERR","scopes":["CHALLENGES","PAGES"]},""" +
                """{"name":" trawl ","url":"http://trawl:8191","enabled":false,"timeoutSeconds":60,""" +
                """"service":"TRAWL","scopes":["SITE_CHECKS","CHALLENGES"]}]"""
    }
}
