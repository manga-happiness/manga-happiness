package app.mangahappiness.server.routes.management

import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.session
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

@Timeout(60)
class ManagementApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson

    @Test
    fun `real HTTP API persists selections actions false settings and reconciles SSE snapshots without private references`() {
        run {
            HttpClient.newHttpClient().use { http ->
                fun start(): TestServer =
                    TestServer.start(
                        directory,
                        properties =
                            mapOf(
                                "manga.data-directory" to directory.resolve("business").toString(),
                                "manga.download-directory" to directory.resolve("downloads").toString(),
                                "manga.scheduler-enabled" to "false",
                            ),
                    )

                fun url(
                    context: TestServer,
                    path: String,
                ): URI = URI("http://127.0.0.1:${context.port}/api$path")

                fun request(
                    context: TestServer,
                    path: String,
                    method: String = "GET",
                    body: String? = null,
                ): HttpResponse<String> {
                    val builder =
                        HttpRequest
                            .newBuilder(url(context, path))
                            .timeout(Duration.ofSeconds(10))
                            .header("Cookie", TestSessions.cookie(context))
                    if (body != null) builder.header("Content-Type", "application/json")
                    return http.send(
                        builder
                            .method(
                                method,
                                body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody(),
                            ).build(),
                        HttpResponse.BodyHandlers.ofString(),
                    )
                }
                lateinit var jobId: String
                start().use { app ->
                    // The controlled source is not installed in the application yet.
                    assertEquals(0, json.readTree(request(app, "/sources").body()).size())
                    assertEquals(409, request(app, "/sources/test.kotlin/filters").statusCode())
                    assertEquals(409, request(app, "/sources/test.kotlin/preferences").statusCode())
                    RunnerFixture.install(app, directory.resolve("business"))
                    assertEquals(200, request(app, "/health").statusCode())
                    assertEquals(
                        "test.kotlin",
                        json
                            .readTree(request(app, "/sources").body())
                            .path(0)
                            .path("id")
                            .asString(),
                    )
                    assertEquals(200, request(app, "/sources/test.kotlin/filters").statusCode())
                    assertEquals(
                        200,
                        request(app, "/sources/test.kotlin/preferences", "PUT", """{"alternativeTitlePref":false}""").statusCode(),
                    )
                    for (blank in listOf("{}", """{"query":""}""", """{"query":"   "}""")) {
                        val rejected = request(app, "/catalog/test.kotlin/search", "POST", blank)
                        assertEquals(400, rejected.statusCode())
                        assertEquals("QUERY_REQUIRED", json.readTree(rejected.body()).path("code").asString())
                    }
                    val search =
                        request(app, "/catalog/test.kotlin/search", "POST", """{"query":"Controlled","requestId":"search-1"}""")
                    assertEquals(200, search.statusCode())
                    // Cancellation is idempotent: finished, unknown and repeated requests are accepted.
                    repeat(2) { assertEquals(204, request(app, "/catalog/searches/search-1/cancel", "POST").statusCode()) }
                    assertEquals(204, request(app, "/catalog/searches/unknown-search/cancel", "POST").statusCode())
                    assertEquals(400, request(app, "/catalog/searches/bad%20id/cancel", "POST").statusCode())
                    assertFalse(search.body().contains("metadata"))
                    assertTrue(search.body().contains("9007199254740993"))
                    val details = request(app, "/catalog/test.kotlin/9007199254740993/details", "POST")
                    assertEquals(200, details.statusCode())
                    assertFalse(details.body().contains("opaque"))
                    val selected = json.readTree(details.body())
                    assertEquals("https://fixture.invalid/manga", selected.path("manga").path("url").asString())
                    assertEquals(
                        "https://fixture.invalid/1",
                        selected
                            .path("chapters")
                            .path(0)
                            .path("url")
                            .asString(),
                    )
                    assertEquals("/api/catalog/test.kotlin/9007199254740993/cover", selected.path("manga").path("coverUrl").asString())
                    val cover =
                        http.send(
                            HttpRequest
                                .newBuilder(url(app, "/catalog/test.kotlin/9007199254740993/cover"))
                                .header("Cookie", TestSessions.cookie(app))
                                .GET()
                                .build(),
                            HttpResponse.BodyHandlers.ofByteArray(),
                        )
                    assertEquals(200, cover.statusCode())
                    assertEquals("image/png", cover.headers().firstValue("Content-Type").orElse(""))
                    assertTrue(
                        cover
                            .body()
                            .take(8)
                            .toByteArray()
                            .contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)),
                    )
                    assertFalse(details.body().contains("private-cover"))
                    val selection = """{"sourceId":"test.kotlin","mangaId":"9007199254740993","chapterIds":["chapter-1"]}"""
                    val submitted = request(app, "/downloads", "POST", selection)
                    assertEquals(200, submitted.statusCode())
                    assertEquals(
                        "https://fixture.invalid/1",
                        json
                            .readTree(submitted.body())
                            .path(0)
                            .path("chapterUrl")
                            .asString(),
                    )
                    assertEquals(
                        "https://fixture.invalid/manga",
                        json
                            .readTree(submitted.body())
                            .path(0)
                            .path("mangaUrl")
                            .asString(),
                    )
                    jobId =
                        json
                            .readTree(submitted.body())
                            .path(0)
                            .path("id")
                            .asString()
                    assertEquals(
                        jobId,
                        json
                            .readTree(request(app, "/downloads", "POST", selection).body())
                            .path(0)
                            .path("id")
                            .asString(),
                    )
                    assertFalse(json.readTree(request(app, "/downloads/$jobId").body()).path("inLibrary").asBoolean())
                    val libraryPath = "/library/test.kotlin/9007199254740993"
                    assertEquals(404, request(app, libraryPath).statusCode())
                    repeat(2) { assertEquals(200, request(app, libraryPath, "PUT").statusCode()) }
                    assertEquals(1, json.readTree(request(app, "/library").body()).size())
                    assertFalse(request(app, libraryPath).body().contains("reference"))
                    assertTrue(json.readTree(request(app, "/downloads/$jobId").body()).path("inLibrary").asBoolean())
                    assertEquals(200, request(app, "$libraryPath/details?forceRefresh=true", "POST").statusCode())
                    for (part in listOf("DETAILS", "CHAPTERS")) {
                        val partial = request(app, "$libraryPath/details?forceRefresh=true&part=$part", "POST")
                        assertEquals(200, partial.statusCode())
                        assertEquals(1, json.readTree(partial.body()).path("chapters").size())
                        assertFalse(partial.body().contains("reference"))
                        assertEquals(
                            200,
                            request(app, "/catalog/test.kotlin/9007199254740993/details?forceRefresh=true&part=$part", "POST").statusCode(),
                        )
                    }
                    assertEquals(200, request(app, "$libraryPath/cover").statusCode())
                    assertEquals(200, request(app, "/downloads/$jobId/cover").statusCode())
                    assertEquals(30, json.readTree(request(app, "/settings/catalog-cache").body()).path("searchTtlMinutes").asInt())
                    val cacheSettings = """{"searchTtlMinutes":10,"detailsTtlMinutes":45}"""
                    assertEquals(200, request(app, "/settings/catalog-cache", "PUT", cacheSettings).statusCode())
                    for (invalid in listOf("0", "-1", "1.5", "9223372036854775807", "\"invalid\"")) {
                        assertEquals(
                            400,
                            request(
                                app,
                                "/settings/catalog-cache",
                                "PUT",
                                """{"searchTtlMinutes":$invalid,"detailsTtlMinutes":45}""",
                            ).statusCode(),
                        )
                    }
                    assertEquals(10, json.readTree(request(app, "/settings/catalog-cache").body()).path("searchTtlMinutes").asInt())
                    assertEquals(1, json.readTree(request(app, "/settings/challenge-solver").body()).path("maxConcurrent").asInt())
                    for (invalid in listOf("""{"maxConcurrent":0}""", """{"maxConcurrent":9}""", """{"maxConcurrent":1.5}""", "{}")) {
                        assertEquals(400, request(app, "/settings/challenge-solver", "PUT", invalid).statusCode())
                    }
                    assertEquals(200, request(app, "/settings/challenge-solver", "PUT", """{"maxConcurrent":3}""").statusCode())
                    assertEquals(3, json.readTree(request(app, "/settings/challenge-solver").body()).path("maxConcurrent").asInt())
                    assertEquals(200, request(app, "/downloads/$jobId/pause", "POST").statusCode())
                    val runtime = request(app, "/runtime")
                    assertEquals(200, runtime.statusCode())
                    val session = json.readTree(runtime.body()).path("sessions").first { it.path("sourceId").asString() == "test.kotlin" }
                    val sessionId = session.path("id").asString()
                    val generation = session.path("generation").asLong()
                    assertTrue(sessionId.isNotBlank())
                    assertFalse(session.has("status"))
                    val rejected =
                        request(
                            app,
                            "/sessions/$sessionId/identity",
                            "PUT",
                            """{"expectedGeneration":$generation,"identity":{"userAgent":"ControlledAgent/1","proxy":null}}""",
                        )
                    assertEquals(400, rejected.statusCode())
                    assertEquals("SESSION_IDENTITY_PROXY_UNSUPPORTED", json.readTree(rejected.body()).path("code").asString())
                    val configured =
                        request(
                            app,
                            "/sessions/$sessionId/identity",
                            "PUT",
                            """{"expectedGeneration":$generation,"identity":{"userAgent":"ControlledAgent/1","cookies":[]}}""",
                        )
                    assertEquals(200, configured.statusCode())
                    val updatedSession = json.readTree(configured.body())
                    assertEquals(sessionId, updatedSession.path("id").asString())
                    assertEquals(generation + 1, updatedSession.path("generation").asLong())
                    assertFalse(updatedSession.has("status"))
                    assertEquals("auto", json.readTree(request(app, "/me/language").body()).path("language").asString())
                    for (language in listOf("auto", "en-us", "pt-br")) {
                        val response = request(app, "/me/language", "PUT", """{"language":"$language"}""")
                        assertEquals(200, response.statusCode())
                        assertEquals(language, json.readTree(response.body()).path("language").asString())
                        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""))
                    }
                    for (invalid in listOf("""{"language":"es-es"}""", """{"language":null}""", "{}", "[]", "not-json")) {
                        val response = request(app, "/me/language", "PUT", invalid)
                        assertEquals(400, response.statusCode())
                        assertEquals("INVALID_REQUEST", json.readTree(response.body()).path("code").asString())
                    }
                    assertEquals("pt-br", json.readTree(request(app, "/me/language").body()).path("language").asString())
                    val settings = """{"maxSources":2,"maxPages":4,"splitTargetHeightPx":4096,"saveAsCbz":false,"splitTallImages":false}"""
                    assertEquals(200, request(app, "/settings", "PUT", settings).statusCode())
                    assertEquals(400, request(app, "/settings", "PUT", """{"maxSources":1.5}""").statusCode())
                    assertEquals(400, request(app, "/settings", "PUT", """{"maxPages":0}""").statusCode())
                    val snapshot = request(app, "/downloads").body()
                    val savedSession = json.readTree(snapshot).path("sessions").first { it.path("id").asString() == sessionId }
                    assertFalse(savedSession.has("status"))
                    for (private in listOf(
                        "metadata",
                        "reference",
                        "operationId",
                        "cookie",
                        "upstreamId",
                    )) {
                        assertFalse(snapshot.contains(private))
                    }
                    val stream =
                        http.send(
                            HttpRequest
                                .newBuilder(url(app, "/events"))
                                .header("Last-Event-ID", "0")
                                .header("Cookie", TestSessions.cookie(app))
                                .GET()
                                .build(),
                            HttpResponse.BodyHandlers.ofInputStream(),
                        )
                    assertEquals(200, stream.statusCode())
                    stream.body().bufferedReader().use { events ->
                        val event = generateSequence { events.readLine() }.takeWhile { it.isNotEmpty() }.joinToString("\n")
                        assertTrue(event.contains("snapshot"))
                        assertTrue(event.contains("PAUSED"))
                        assertFalse(event.contains("reference"))
                        val data = event.lineSequence().first { it.startsWith("data:") }.removePrefix("data:")
                        val eventSession = json.readTree(data).path("sessions").first { it.path("id").asString() == sessionId }
                        assertFalse(eventSession.has("status"))
                    }
                }
                start().use { app ->
                    RunnerFixture.install(app, directory.resolve("business"))
                    assertEquals(false, json.readTree(request(app, "/settings").body()).path("saveAsCbz").asBoolean())
                    assertEquals("pt-br", json.readTree(request(app, "/me/language").body()).path("language").asString())
                    assertEquals(false, json.readTree(request(app, "/settings").body()).path("splitTallImages").asBoolean())
                    assertEquals("PAUSED", json.readTree(request(app, "/downloads/$jobId").body()).path("status").asString())
                    assertEquals(
                        "https://fixture.invalid/1",
                        json.readTree(request(app, "/downloads/$jobId").body()).path("chapterUrl").asString(),
                    )
                    assertEquals(10, json.readTree(request(app, "/settings/catalog-cache").body()).path("searchTtlMinutes").asInt())
                    assertEquals(45, json.readTree(request(app, "/settings/catalog-cache").body()).path("detailsTtlMinutes").asInt())
                    assertEquals(3, json.readTree(request(app, "/settings/challenge-solver").body()).path("maxConcurrent").asInt())
                    val libraryPath = "/library/test.kotlin/9007199254740993"
                    assertEquals(200, request(app, libraryPath).statusCode())
                    assertEquals(200, request(app, "$libraryPath/cover").statusCode())
                    assertEquals(200, request(app, "/downloads/$jobId/cover").statusCode())
                    assertEquals(200, request(app, "/downloads/$jobId/resume", "POST").statusCode())
                    assertEquals(200, request(app, "/downloads/$jobId/cancel", "POST").statusCode())
                    assertEquals(409, request(app, "/downloads/$jobId/resume", "POST").statusCode())
                    repeat(2) { assertEquals(204, request(app, libraryPath, "DELETE").statusCode()) }
                    assertEquals(404, request(app, libraryPath).statusCode())
                    assertEquals(404, request(app, "/downloads/$jobId").statusCode())
                    assertEquals(404, request(app, "/downloads/$jobId/cover").statusCode())
                }
            }
        }
    }
}
