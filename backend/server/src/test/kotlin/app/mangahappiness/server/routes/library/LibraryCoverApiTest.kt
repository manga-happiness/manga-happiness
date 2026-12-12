package app.mangahappiness.server.routes.library

import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisor
import app.mangahappiness.server.http.query
import app.mangahappiness.server.testing.RunnerFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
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

@Timeout(90)
class LibraryCoverApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson
    private val http = HttpClient.newHttpClient()

    private fun url(
        app: TestServer,
        path: String,
    ): URI = URI("http://127.0.0.1:${app.port}${if (path.startsWith("/api")) "" else "/api"}$path")

    private fun call(
        app: TestServer,
        path: String,
        method: String = "GET",
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(url(app, path)).timeout(Duration.ofSeconds(60)).header("Cookie", TestSessions.cookie(app))
        if (body != null) builder.header("Content-Type", "application/json")
        headers.forEach(builder::header)
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun HttpResponse<ByteArray>.tree() = json.readTree(String(body()))

    private fun start(vararg extra: Pair<String, String>): TestServer =
        TestServer.start(
            directory,
            properties =
                mapOf(
                    "manga.data-directory" to directory.resolve("business").toString(),
                    "manga.download-directory" to directory.resolve("downloads").toString(),
                    "manga.scheduler-enabled" to "false",
                ) +
                    extra.associate { (key, value) ->
                        (if (key == "spring.flyway.locations") "manga.sqlite.migration-locations" else key) to
                            value
                    },
        )

    @Test
    fun `stored library covers survive runner outages refreshes and detachment with content validation`() {
        val control = Files.writeString(directory.resolve("control.json"), "{}")
        try {
            lateinit var libraryId: String
            lateinit var stableCover: String
            lateinit var stableTag: String
            lateinit var stableBytes: ByteArray
            start().use { app ->
                RunnerFixture.install(app, directory.resolve("business"), control)
                assertEquals(200, call(app, "/catalog/test.kotlin/search", "POST", """{"query":"Controlled"}""").statusCode())
                assertEquals(200, call(app, "/catalog/test.kotlin/9007199254740993/details", "POST").statusCode())
                val selection = """{"sourceId":"test.kotlin","mangaId":"9007199254740993","chapterIds":["chapter-1"]}"""
                val jobId =
                    call(app, "/downloads", "POST", selection)
                        .tree()
                        .path(0)
                        .path("id")
                        .asString()
                // Saving the work stores its cover once; the library publishes a content-versioned address.
                val saved = call(app, "/library/test.kotlin/9007199254740993", "PUT").tree()
                libraryId = saved.path("manga").path("libraryId").asString()
                val coverUrl = saved.path("manga").path("coverUrl").asString()
                assertTrue(coverUrl.matches(Regex("/api/library/entries/$libraryId/cover\\?v=[0-9a-f]{12}")), coverUrl)
                assertEquals(
                    coverUrl,
                    call(app, "/library")
                        .tree()
                        .path(0)
                        .path("coverUrl")
                        .asString(),
                )
                val first = call(app, coverUrl, headers = mapOf("Accept-Encoding" to "gzip, br"))
                assertEquals(200, first.statusCode())
                assertEquals("image/png", first.headers().firstValue("Content-Type").orElse(""))
                assertTrue(first.headers().firstValue("Content-Encoding").isEmpty)
                val cacheControl = first.headers().firstValue("Cache-Control").orElse("")
                assertTrue(cacheControl.contains("no-cache") && cacheControl.contains("private"), cacheControl)
                val etag = first.headers().firstValue("ETag").orElseThrow()
                assertTrue(etag.matches(Regex("\"[0-9a-f]{64}\"")), etag)
                assertTrue(coverUrl.endsWith(etag.substring(1, 13)))
                val revalidated = call(app, coverUrl, headers = mapOf("If-None-Match" to etag))
                assertEquals(304, revalidated.statusCode())
                assertEquals(0, revalidated.body().size)
                val legacyPath = call(app, "/library/test.kotlin/9007199254740993/cover")
                assertEquals(etag, legacyPath.headers().firstValue("ETag").orElse(""))
                // Downloads of a saved work share the stored copy.
                val jobCover = call(app, "/downloads/$jobId").tree().path("coverUrl").asString()
                assertEquals("/api/downloads/$jobId/cover?v=${etag.substring(1, 13)}", jobCover)
                assertEquals(etag, call(app, jobCover).headers().firstValue("ETag").orElse(""))
                // A manual refresh replaces the cover and its address.
                Files.writeString(control, """{"coverVariant":"second"}""")
                val refreshed = call(app, "/library/entries/$libraryId/cover/refresh", "POST")
                assertEquals(200, refreshed.statusCode())
                stableCover = refreshed.tree().path("coverUrl").asString()
                assertNotEquals(coverUrl, stableCover)
                assertEquals(
                    stableCover,
                    call(app, "/library/entries/$libraryId")
                        .tree()
                        .path("manga")
                        .path("coverUrl")
                        .asString(),
                )
                val replaced = call(app, stableCover)
                stableTag = replaced.headers().firstValue("ETag").orElseThrow()
                stableBytes = replaced.body()
                assertNotEquals(etag, stableTag)
                assertEquals(200, call(app, coverUrl, headers = mapOf("If-None-Match" to etag)).statusCode())
                // A failed refresh reports a typed error and keeps the stored cover.
                Files.writeString(control, """{"coverFails":true}""")
                val failed = call(app, "/library/entries/$libraryId/cover/refresh", "POST")
                assertTrue(failed.statusCode() >= 400, "${failed.statusCode()}")
                assertFalse(
                    failed
                        .tree()
                        .path("code")
                        .asString()
                        .isBlank(),
                )
                assertArrayEquals(stableBytes, call(app, stableCover).body())
                assertEquals(
                    stableCover,
                    call(app, "/library")
                        .tree()
                        .path(0)
                        .path("coverUrl")
                        .asString(),
                )
                // With the runner gone, stored covers are still served and refreshes fail without losing them.
                Files.writeString(RunnerFixture.outage(directory), "down")
                app.get<RunnerSupervisor>().restart()
                assertArrayEquals(stableBytes, call(app, stableCover).body())
                assertEquals(stableTag, call(app, "/downloads/$jobId/cover").headers().firstValue("ETag").orElse(""))
                val offline = call(app, "/library/entries/$libraryId/cover/refresh", "POST")
                assertTrue(offline.statusCode() >= 500, "${offline.statusCode()}")
                assertArrayEquals(stableBytes, call(app, stableCover).body())
            }
            // Detached entries keep showing their stored cover; refreshing it is not available.
            start("spring.flyway.locations" to "classpath:db/migration,classpath:db/cover-detach").use { app ->
                val entry = call(app, "/library/entries/$libraryId").tree()
                assertEquals("unknown", entry.path("manga").path("sourceId").asString())
                assertEquals(stableCover, entry.path("manga").path("coverUrl").asString())
                val served = call(app, stableCover)
                assertEquals(200, served.statusCode())
                assertEquals(stableTag, served.headers().firstValue("ETag").orElse(""))
                assertArrayEquals(stableBytes, served.body())
                val refresh = call(app, "/library/entries/$libraryId/cover/refresh", "POST")
                assertEquals(409, refresh.statusCode())
                assertEquals("LIBRARY_SOURCE_UNKNOWN", refresh.tree().path("code").asString())
                assertEquals(204, call(app, "/library/entries/$libraryId", "DELETE").statusCode())
                assertEquals(404, call(app, stableCover).statusCode())
                val covers = directory.resolve("business/data/library-covers")
                assertTrue(Files.list(covers).use { it.toList() }.isEmpty())
            }
        } finally {
            http.close()
        }
    }
}
