package app.mangahappiness.server.routes.logs

import app.mangahappiness.application.models.LogFilter
import app.mangahappiness.application.models.LogLevel
import app.mangahappiness.application.models.LogOrigin
import app.mangahappiness.infrastructure.runtime.channel.ProcessLogEntry
import app.mangahappiness.infrastructure.runtime.channel.ProcessLogWriter
import app.mangahappiness.infrastructure.runtime.channel.ProcessRole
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
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.UUID

/** The log screen API: administrators only, server-side filters, cursors with gaps, export and size. */
@Timeout(120)
class LogApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()
    private val logger = LoggerFactory.getLogger("app.mangahappiness.test.logs")

    private fun TestServer.call(
        path: String,
        cookie: String,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(URI("$base/api$path"))
                .timeout(Duration.ofSeconds(60))
                .header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun TestServer.account(
        admin: String,
        name: String,
        role: String,
    ): String {
        val created = call("/users", admin, "POST", """{"username":"$name","password":"$name-password","role":"$role"}""")
        assertEquals(200, created.statusCode(), created.body())
        return TestSessions.signIn("$base/api", "/auth/login", name, "$name-password")
    }

    private fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8)

    private fun HttpResponse<String>.noStore() =
        assertEquals("no-store", headers().firstValue("Cache-Control").orElse(""), uri().toString())

    @Test
    fun `curators and readers are forbidden and never see a record`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val curator = app.account(admin, "caio", "curator")
            val reader = app.account(admin, "rita", "reader")
            val routes =
                listOf(
                    Triple("/logs", "GET", null),
                    Triple("/logs/export", "GET", null),
                    Triple("/settings/logs", "GET", null),
                    Triple("/settings/logs", "PUT", """{"bufferMegabytes":2}"""),
                )
            for (cookie in listOf(curator, reader)) {
                for ((path, method, body) in routes) {
                    val response = app.call(path, cookie, method, body)
                    assertEquals(403, response.statusCode(), "$method $path")
                    assertFalse(response.body().contains("records"))
                }
            }
            assertEquals(4, TestJson.readTree(app.call("/settings/logs", admin).body()).path("bufferMegabytes").asInt())
        }
    }

    @Test
    fun `queries filter on the server and page with cursors and gaps`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val marker = UUID.randomUUID().toString()
            MDC.put("ctx.source", "pt.mangaflix")
            try {
                logger.atError().addKeyValue("tag.cdn", "b").log("$marker failed <script>")
            } finally {
                MDC.remove("ctx.source")
            }
            logger.warn("$marker warned")
            repeat(5) { logger.info("$marker info $it") }

            val errors =
                app.call(
                    "/logs?levels=error&text=${encode(marker)}&ctx=${encode("source:pt.mangaflix")}&tags=${encode("cdn=b")}&origin=backend",
                    admin,
                )
            assertEquals(200, errors.statusCode(), errors.body())
            errors.noStore()
            val records = TestJson.readTree(errors.body()).path("records")
            assertEquals(1, records.size())
            val record = records.path(0)
            assertEquals("error", record.path("level").asString())
            assertEquals("backend", record.path("origin").asString())
            assertEquals("$marker failed <script>", record.path("message").asString())
            assertEquals("pt.mangaflix", record.path("context").path("source").asString())
            assertEquals("b", record.path("tags").path("cdn").asString())

            val firstPage = TestJson.readTree(app.call("/logs?text=${encode(marker)}&limit=3", admin).body())
            assertEquals(3, firstPage.path("records").size())
            assertTrue(firstPage.path("hasOlder").asBoolean())
            val older =
                TestJson.readTree(app.call("/logs?text=${encode(marker)}&before=${firstPage.path("olderCursor").asString()}", admin).body())
            assertEquals(4, older.path("records").size())
            logger.info("$marker later")
            val next =
                TestJson.readTree(
                    app.call("/logs?text=${encode(marker)}&after=${firstPage.path("cursor").asString()}", admin).body(),
                )
            assertEquals(listOf("$marker later"), next.path("records").map { it.path("message").asString() })
            assertTrue(next.path("gap").isMissingNode || next.path("gap").isNull)

            val otherRun =
                app.components.logs.buffer
                    .page(LogFilter(), null, null, 1)
                    .cursor
                    .copy(runId = "0000")
            val reset = TestJson.readTree(app.call("/logs?limit=1&after=${otherRun.encode()}", admin).body())
            assertEquals("reset", reset.path("gap").asString())
            val retention =
                app.components.logs.buffer
                    .page(LogFilter(), null, null, 1)
                    .cursor
                    .copy(sequence = 0)
            app.call("/settings/logs", admin, "PUT", """{"bufferMegabytes":1}""")
            repeat(4_000) { logger.info("$marker filler $it ${"x".repeat(200)}") }
            assertEquals(
                "retention",
                TestJson.readTree(app.call("/logs?limit=1&after=${retention.encode()}", admin).body()).path("gap").asString(),
            )

            for (malformed in listOf("tags=cdn", "levels=fatal", "ctx=origin:solver", "limit=0", "after=nope", "text=${"x".repeat(513)}")) {
                val response = app.call("/logs?$malformed", admin)
                assertEquals(422, response.statusCode(), malformed)
                assertEquals("LOG_FILTER_INVALID", TestJson.readTree(response.body()).path("code").asString())
                response.noStore()
            }
        }
    }

    @Test
    fun `the export streams the filtered buffer as an attachment after the mark`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val marker = UUID.randomUUID().toString()
            logger.error("$marker before", IllegalStateException("boom"))
            val mark = TestJson.readTree(app.call("/logs?limit=1", admin).body()).path("cursor").asString()
            logger.error("$marker after", IllegalStateException("boom"))
            logger.info("$marker info")

            val all = app.call("/logs/export?levels=error&text=${encode(marker)}", admin)
            assertEquals(200, all.statusCode())
            all.noStore()
            assertTrue(
                all
                    .headers()
                    .firstValue("Content-Type")
                    .orElse("")
                    .startsWith("text/plain"),
            )
            assertTrue(
                Regex("""attachment; filename="manga-happiness-logs-\d{8}-\d{6}Z\.log"""")
                    .matches(all.headers().firstValue("Content-Disposition").orElse("")),
            )
            val lines = all.body().lines()
            assertTrue(lines.any { it.contains("ERROR backend") && it.endsWith(": $marker before") }, all.body())
            assertTrue(lines.any { it.startsWith("    java.lang.IllegalStateException: boom") }, all.body())
            assertFalse(all.body().contains("$marker info"))

            val afterMark = app.call("/logs/export?levels=error&text=${encode(marker)}&after=$mark", admin).body()
            assertFalse(afterMark.contains("$marker before"))
            assertTrue(afterMark.contains("$marker after"))
        }
    }

    @Test
    fun `a source warning reaches the buffer from the real runner with its context and tags`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val control = Files.writeString(directory.resolve("control.json"), """{"logWarning":true}""")
            RunnerFixture.install(app, directory.resolve("business"), control)
            assertEquals(200, app.call("/catalog/test.kotlin/search", admin, "POST", """{"query":"Controlled"}""").statusCode())
            val filter = LogFilter(origins = setOf(LogOrigin.RUNNER), text = "page without image")
            val deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos()
            var records =
                app.components.logs.buffer
                    .page(filter, null, null, 10)
                    .records
            while (records.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(100)
                records =
                    app.components.logs.buffer
                        .page(filter, null, null, 10)
                        .records
            }
            val record = records.single()
            assertEquals(LogLevel.WARN, record.level)
            assertTrue(record.label.orEmpty().startsWith("runner-g"), record.label)
            assertEquals("test.kotlin", record.context["source"])
            assertEquals("interactive", record.context["wait"])
            assertTrue(record.context.containsKey("op") && record.context.containsKey("worker"), record.context.toString())
            assertEquals(mapOf("cdn" to "b", "source" to "forged"), record.tags)

            val listed =
                TestJson.readTree(
                    app.call("/logs?origin=runner&ctx=${encode("source:test.kotlin")}&tags=${encode("cdn=b")}", admin).body(),
                )
            assertEquals(
                "warn",
                listed
                    .path("records")
                    .path(0)
                    .path("level")
                    .asString(),
            )
        }
    }

    @Test
    fun `a runner trace reaches the administrator logs`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val message = "Source HTTP 200 GET https://source.test"
            ProcessLogWriter.of(ProcessRole.RUNNER, "runner-test")(
                ProcessLogEntry(LogLevel.TRACE, message, context = mapOf("source" to "test.kotlin")),
            )

            val response = app.call("/logs?levels=trace&origin=runner&text=${encode(message)}", admin)
            assertEquals(200, response.statusCode(), response.body())
            val records = TestJson.readTree(response.body()).path("records")
            assertEquals(1, records.size(), response.body())
            val record = records.path(0)
            assertEquals("trace", record.path("level").asString())
            assertEquals(message, record.path("message").asString())
            assertEquals("test.kotlin", record.path("context").path("source").asString())
        }
    }

    @Test
    fun `the buffer size is validated and a smaller size evicts at once`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val buffer = app.components.logs.buffer
            assertEquals(200, app.call("/settings/logs", admin, "PUT", """{"bufferMegabytes":8}""").statusCode())
            val marker = UUID.randomUUID().toString()
            logger.info("$marker reached the buffer")
            assertEquals(1, buffer.page(LogFilter(text = marker), null, null, 10).records.size)
            repeat(12_000) { logger.info("$marker ${"y".repeat(300)}") }
            assertTrue(buffer.size() > 1024L * 1024)

            val saved = app.call("/settings/logs", admin, "PUT", """{"bufferMegabytes":1}""")
            assertEquals(200, saved.statusCode())
            saved.noStore()
            assertTrue(buffer.size() <= 1024L * 1024)
            for (invalid in listOf(0, 65)) {
                val refused = app.call("/settings/logs", admin, "PUT", """{"bufferMegabytes":$invalid}""")
                assertEquals(422, refused.statusCode())
                assertEquals("LOG_SETTINGS_INVALID", TestJson.readTree(refused.body()).path("code").asString())
            }
            assertEquals(1, TestJson.readTree(app.call("/settings/logs", admin).body()).path("bufferMegabytes").asInt())
        }
    }
}
