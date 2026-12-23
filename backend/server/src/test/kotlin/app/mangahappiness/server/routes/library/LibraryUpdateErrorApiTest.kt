package app.mangahappiness.server.routes.library

import app.mangahappiness.application.models.CheckAttempt
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.domain.models.library.ChapterCheckItem
import app.mangahappiness.domain.models.library.CheckOutcome
import app.mangahappiness.domain.models.library.CheckRunState
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.ReadingLibraryFixture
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
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/** The works with a failed chapter check over the public API: their list, a new attempt and the cleanup. */
@Timeout(120)
class LibraryUpdateErrorApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()

    private fun TestServer.call(
        path: String,
        cookie: String = TestSessions.cookie(this),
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

    private fun TestServer.json(
        path: String,
        cookie: String = TestSessions.cookie(this),
        method: String = "GET",
        body: String? = null,
    ): JsonNode {
        val response = call(path, cookie, method, body)
        assertEquals(200, response.statusCode(), "$method $path: ${response.body()}")
        return TestJson.readTree(response.body())
    }

    private fun TestServer.account(role: String): String {
        json("/users", method = "POST", body = """{"username":"$role-user","password":"$role-password","role":"$role"}""")
        return TestSessions.signIn("$base/api", "/auth/login", "$role-user", "$role-password")
    }

    private fun waitUntil(
        what: String,
        ready: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos()
        while (!ready()) {
            check(System.nanoTime() < deadline) { "$what did not happen" }
            Thread.sleep(50)
        }
    }

    private fun titles(page: JsonNode) = page.path("items").map { it.path("title").asString() }

    private fun groups(page: JsonNode) =
        page.path("groups").map {
            Triple(
                it.path("code").asString(),
                it.path("httpStatus").let { status -> if (status.isNull) null else status.asInt() },
                it.path("count").asInt(),
            )
        }

    @Test
    fun `curators list, filter and clear the failed works, and readers see nothing of them`() {
        val downloads = Files.createDirectories(directory.resolve("downloads")).toRealPath()
        TestServer.start(directory, downloads).use { app ->
            val curator = app.account("curator")
            val reader = app.account("reader")
            val fixture = ReadingLibraryFixture(app, downloads).also { it.install() }
            val checks = app.components.persistence.component<ChapterCheckStore>()

            fun add(
                title: String,
                mangaId: String,
            ) = fixture.library.add(fixture.snapshot(title, mangaId, listOf("$mangaId-1" to "1")))

            fun failed(
                libraryId: String,
                code: String,
                httpStatus: Int?,
                at: Long,
                waiting: String? = null,
            ) = checks.record(
                "run",
                ChapterCheckItem(
                    libraryId,
                    libraryId,
                    "test.kotlin",
                    if (waiting == null) CheckOutcome.FAILED else CheckOutcome.SKIPPED,
                    code,
                    at = at,
                    httpStatus = httpStatus,
                ),
                CheckAttempt(at, 1, waiting),
            )

            val kept = fixture.library.add(fixture.snapshot("Baixada", "manga", listOf("ch1" to "1")))
            fixture.complete("job-1", "ch1", cbz = false)
            val other = add("Outra", "other")
            val adult = add("Adulta", "adult")
            val waiting = add("Esperando", "waiting")
            assertEquals(
                200,
                app
                    .call(
                        "/library/entries/${adult.libraryId}/nsfw",
                        method = "PUT",
                        body = """{"value":"YES","expected":"${adult.nsfw.name}"}""",
                    ).statusCode(),
            )

            for ((path, method, body) in listOf(
                Triple("/library/update-errors", "GET", null),
                Triple("/library/update-errors/count", "GET", null),
                Triple("/library/update-errors/retry", "POST", "{}"),
                Triple("/library/update-errors/clear", "POST", """{"asOf":1}"""),
            )) {
                val refused = app.call(path, reader, method, body)
                assertEquals(403, refused.statusCode(), "$method $path")
                assertFalse("groups" in refused.body())
            }
            val empty = app.json("/library/update-errors", curator)
            assertEquals(0, empty.path("total").asInt())
            assertFalse(empty.path("running").asBoolean())

            checks.start("run", DiscoveryOrigin.MANUAL, null, 100)
            failed(kept.libraryId, "HTTP_ERROR", 404, 100)
            failed(other.libraryId, "HTTP_ERROR", 503, 110)
            failed(adult.libraryId, "HTTP_ERROR", 404, 120)
            // This verification expired without anyone solving it, so it becomes a failure.
            app.get<QueueStore>().saveIntervention(
                Intervention("expired", "session", "test.kotlin", "EXPIRED", "CHALLENGE", emptyList(), 1, 1, endReason = "EXPIRED"),
            )
            failed(waiting.libraryId, "INTERVENTION_REQUIRED", null, 130, waiting = "expired")
            assertEquals(3, app.json("/library/update-errors/count", curator).path("total").asInt())
            app.components.library.updateErrors
                .reconcile()
            assertEquals(4, app.json("/library/update-errors/count", curator).path("total").asInt())
            val report = app.json("/automation/checks/runs/run/items").path("items").associateBy { it.path("libraryId").asString() }
            assertEquals("FAILED", report.getValue(waiting.libraryId).path("outcome").asString())
            assertEquals("VERIFICATION_EXPIRED", report.getValue(waiting.libraryId).path("reason").asString())
            assertEquals(404, report.getValue(kept.libraryId).path("httpStatus").asInt())
            val running = app.json("/automation/checks").path("running")
            assertEquals("LIBRARY", running.path("scope").asString())
            assertEquals(4, running.path("counts").path("failed").asInt())
            assertEquals(0, running.path("counts").path("skipped").asInt())

            val first = app.json("/library/update-errors?limit=2", curator)
            assertTrue(first.path("running").asBoolean())
            assertEquals(
                listOf(Triple("HTTP_ERROR", 404, 2), Triple("HTTP_ERROR", 503, 1), Triple("VERIFICATION_EXPIRED", null, 1)),
                groups(first),
            )
            assertEquals(listOf("Adulta", "Baixada"), titles(first))
            assertEquals(
                listOf("Outra", "Esperando"),
                titles(app.json("/library/update-errors?limit=2&cursor=${first.path("next").asString()}", curator)),
            )
            assertEquals(400, app.call("/library/update-errors?cursor=broken!", curator).statusCode())

            val hidden = app.json("/library/update-errors?hideNsfw=true", curator)
            assertEquals(3 to 1, hidden.path("total").asInt() to hidden.path("hiddenNsfw").asInt())
            assertEquals(Triple("HTTP_ERROR", 404, 1), groups(hidden).first())
            val downloaded = app.json("/library/update-errors?statuses=downloaded", curator)
            assertEquals(listOf("Baixada"), titles(downloaded))
            assertEquals(1, downloaded.path("groups").size())

            // Another run is in progress.
            val busy = app.call("/library/update-errors/retry", curator, "POST", "{}")
            assertEquals(409, busy.statusCode())
            assertEquals("CHECK_ALREADY_RUNNING", TestJson.readTree(busy.body()).path("code").asString())
            checks.finish("run", CheckRunState.COMPLETED, 200)

            // A failure recorded after the list was read survives the cleanup, and so do the works the filter hides.
            val asOf = hidden.path("asOf").asLong()
            checks.start("run-2", DiscoveryOrigin.MANUAL, null, 300)
            checks.record(
                "run-2",
                ChapterCheckItem(other.libraryId, "Outra", "test.kotlin", CheckOutcome.FAILED, "TIMEOUT", at = asOf + 1),
                CheckAttempt(300, 1),
            )
            checks.finish("run-2", CheckRunState.COMPLETED, 400)
            val cleared = app.json("/library/update-errors/clear", curator, "POST", """{"asOf":$asOf,"hideNsfw":true}""")
            assertEquals(2, cleared.path("cleared").asInt())
            assertEquals(listOf("Adulta", "Outra"), titles(app.json("/library/update-errors", curator)))
            assertEquals(2, app.json("/library/update-errors/count", curator).path("total").asInt())
            // The cleared works stay in the library.
            assertEquals(200, app.call("/library/entries/${kept.libraryId}", curator).statusCode())
        }
    }

    @Test
    fun `a work the site no longer has fails with its status until a retry finds it`() {
        val control = Files.writeString(directory.resolve("control.json"), """{"publicationStatus":"ongoing"}""")
        TestServer.start(directory).use { app ->
            RunnerFixture.install(app, directory.resolve("business"), control)
            val curator = app.account("curator")
            app.json("/catalog/test.kotlin/search", method = "POST", body = """{"query":"Controlled"}""")
            app.json("/catalog/test.kotlin/9007199254740993/details", method = "POST")
            val libraryId =
                app
                    .json("/library/test.kotlin/9007199254740993", method = "PUT")
                    .path("manga")
                    .path("libraryId")
                    .asString()

            fun idle() = waitUntil("the end of the run") { app.json("/automation/checks").path("running").isNull }

            Files.writeString(control, """{"missingMangaIds":["9007199254740993"]}""")
            app.json("/automation/checks/run", curator, "POST", """{"libraryId":"$libraryId"}""")
            idle()
            val failed = app.json("/library/update-errors", curator)
            assertEquals(listOf(Triple("HTTP_ERROR", 404, 1)), groups(failed))
            assertTrue(
                failed
                    .path("items")
                    .path(0)
                    .path("retryable")
                    .asBoolean(),
            )
            // Requests of the work itself answer as before, without the status the interface explains for repositories.
            val details =
                app.call(
                    "/library/entries/$libraryId/details",
                    curator,
                    "POST",
                    """{"expectedBindingRevision":1,"part":"CHAPTERS"}""",
                )
            assertEquals("HTTP_ERROR", TestJson.readTree(details.body()).path("code").asString(), details.body())
            assertTrue(TestJson.readTree(details.body()).path("httpStatus").isNull, details.body())

            Files.writeString(control, """{"chapterCount":1}""")
            val retry = app.json("/library/update-errors/retry", curator, "POST", """{"libraryId":"$libraryId"}""")
            assertEquals("RETRY", retry.path("scope").asString())
            assertEquals(1, retry.path("counts").path("total").asInt())
            idle()
            assertEquals(0, app.json("/library/update-errors/count", curator).path("total").asInt())
            assertEquals(
                "RETRY",
                app
                    .json("/automation/checks")
                    .path("latest")
                    .path("scope")
                    .asString(),
            )

            val nothing = app.call("/library/update-errors/retry", curator, "POST", "{}")
            assertEquals(409, nothing.statusCode())
            assertEquals("NOTHING_TO_RETRY", TestJson.readTree(nothing.body()).path("code").asString())
        }
    }
}
