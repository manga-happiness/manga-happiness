package app.mangahappiness.server.routes.library

import app.mangahappiness.application.services.ChapterCheckCoordinator
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.server.http.query
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.RunnerFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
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

/** A scheduled chapter check end to end: real runner fixture, real SQLite and the public API. */
@Timeout(120)
class ChapterCheckApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson
    private val http = HttpClient.newHttpClient()

    private fun call(
        app: TestServer,
        path: String,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(URI("${app.base}/api$path"))
                .timeout(Duration.ofSeconds(60))
                .header("Cookie", TestSessions.cookie(app))
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.tree(): JsonNode = json.readTree(body())

    /** Waits for the run in progress to finish and returns the checks with the latest run. */
    private fun finished(app: TestServer): JsonNode {
        val deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos()
        while (true) {
            val checks = call(app, "/automation/checks").tree()
            if (checks.path("running").isNull && !checks.path("latest").isNull) return checks
            check(System.nanoTime() < deadline) { "chapter check did not finish" }
            Thread.sleep(50)
        }
    }

    private fun chapterCalls(stats: Path): Int = json.readTree(Files.readString(stats)).path("chapters").asInt()

    @Test
    fun `a scheduled check discovers new chapters and a challenged source is skipped without retries`() {
        val control = Files.writeString(directory.resolve("control.json"), """{"publicationStatus":"ongoing"}""")
        val stats = directory.resolve("stats.json")
        run {
            TestServer
                .start(directory)
                .use { app ->
                    RunnerFixture.install(app, directory.resolve("business"), control, stats)
                    assertEquals(200, call(app, "/catalog/test.kotlin/search", "POST", """{"query":"Controlled"}""").statusCode())
                    assertEquals(200, call(app, "/catalog/test.kotlin/9007199254740993/details", "POST").statusCode())
                    val libraryId =
                        call(app, "/library/test.kotlin/9007199254740993", "PUT")
                            .tree()
                            .path("manga")
                            .path("libraryId")
                            .asString()

                    val initial = call(app, "/library/entries/$libraryId/check-schedule").tree()
                    val nextCheckAt = initial.path("nextCheckAt").asLong()
                    assertEquals("AUTO", initial.path("mode").asString())
                    assertTrue(nextCheckAt > System.currentTimeMillis())
                    assertEquals(204, call(app, "/me/library/entries", "POST", """{"libraryIds":["$libraryId"]}""").statusCode())
                    val forecast = call(app, "/me/updates/calendar?from=$nextCheckAt&until=${nextCheckAt + 1}").tree().path("items").path(0)
                    assertEquals(libraryId, forecast.path("libraryId").asString())
                    assertEquals(nextCheckAt, forecast.path("nextCheckAt").asLong())
                    val schedules = app.components.persistence.component<ChapterCheckStore>()
                    schedules.saveSchedule(schedules.schedule(libraryId).copy(nextCheckAt = System.currentTimeMillis()))

                    // The source now lists chapters 3, 2 and 1; the scheduled run picks up the due work.
                    Files.writeString(control, """{"chapterCount":3}""")
                    val saved = call(app, "/automation/checks/settings", "PUT", """{"intervalHours":24}""")
                    assertEquals(200, saved.statusCode())
                    assertEquals(24, saved.tree().path("intervalHours").asInt())
                    app.get(ChapterCheckCoordinator::class.java).tick()
                    val scheduled = finished(app).path("latest")
                    assertEquals("SCHEDULED", scheduled.path("origin").asString())
                    assertEquals("COMPLETED", scheduled.path("state").asString())
                    val item = scheduled.path("items").path(0)
                    assertEquals("CHECKED", item.path("outcome").asString())
                    assertEquals(2, item.path("discovered").asInt())
                    val details = call(app, "/library/entries/$libraryId").tree()
                    assertEquals(3, details.path("chapters").size())
                    val schedule = call(app, "/library/entries/$libraryId/check-schedule").tree()
                    assertEquals("AUTO", schedule.path("mode").asString())
                    assertTrue(schedule.path("nextCheckAt").asLong() > 0)

                    // A challenge without a verification URL fails the check without asking for a person.
                    Files.writeString(control, """{"chapterCount":3,"chaptersChallenge":true}""")
                    val before = chapterCalls(stats)
                    assertEquals(200, call(app, "/automation/checks/run", "POST", "{}").statusCode())
                    val challenged = finished(app).path("latest")
                    assertEquals("MANUAL", challenged.path("origin").asString())
                    val failed = challenged.path("items").path(0)
                    assertEquals("FAILED", failed.path("outcome").asString())
                    assertEquals("BROWSER_FAILED", failed.path("reason").asString())
                    assertEquals(before + 1, chapterCalls(stats))
                    // Nothing vanished: the failed refresh changed no chapter.
                    assertEquals(3, call(app, "/library/entries/$libraryId").tree().path("chapters").size())
                }
        }
    }
}
