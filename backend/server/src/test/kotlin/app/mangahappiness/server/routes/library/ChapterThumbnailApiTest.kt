package app.mangahappiness.server.routes.library

import app.mangahappiness.server.testing.RunnerFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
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

/** The `chapter-thumbnails` routes, the chapter list links and the storage line, against the fixture runner. */
@Timeout(120)
class ChapterThumbnailApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson
    private val http = HttpClient.newHttpClient()

    private fun call(
        app: TestServer,
        path: String,
        method: String = "GET",
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
        cookie: String = TestSessions.cookie(app),
    ): HttpResponse<ByteArray> {
        val target = URI("http://127.0.0.1:${app.port}${if (path.startsWith("/api")) "" else "/api"}$path")
        val builder = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(60)).header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        headers.forEach(builder::header)
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun HttpResponse<ByteArray>.tree() = json.readTree(String(body()))

    private fun counter(
        stats: Path,
        name: String,
    ): Int = runCatching { json.readTree(Files.readString(stats)).path(name).asInt() }.getOrDefault(0)

    private fun thumbnailOf(details: HttpResponse<ByteArray>): String =
        details
            .tree()
            .path("chapters")
            .path(0)
            .path("thumbnailUrl")
            .asString()

    @Test
    fun `thumbnails are captured when shown, stored, revalidated, live in the catalog and deleted from storage`() {
        val control = Files.writeString(directory.resolve("control.json"), """{"thumbnails":true}""")
        val stats = directory.resolve("stats.json")
        try {
            TestServer
                .start(
                    directory,
                    properties =
                        mapOf(
                            "manga.data-directory" to directory.resolve("business").toString(),
                            "manga.download-directory" to directory.resolve("downloads").toString(),
                            "manga.scheduler-enabled" to "false",
                        ),
                ).use { app ->
                    RunnerFixture.install(app, directory.resolve("business"), control, stats)
                    assertEquals(200, call(app, "/catalog/test.kotlin/search", "POST", """{"query":"Controlled"}""").statusCode())
                    val catalog = call(app, "/catalog/test.kotlin/9007199254740993/details", "POST")
                    assertEquals(200, catalog.statusCode())
                    // A catalog chapter links its live thumbnail, which a curator gets with a short private cache.
                    val live = thumbnailOf(catalog)
                    assertEquals("api/catalog/test.kotlin/9007199254740993/chapters/chapter-1/thumbnail", live)
                    val fetched = call(app, "/$live")
                    assertEquals(200, fetched.statusCode(), fetched.body().decodeToString())
                    assertEquals("max-age=300, private", fetched.headers().firstValue("Cache-Control").orElse(""))
                    assertEquals(1, counter(stats, "thumbnails"))

                    // A reader never reaches a work outside the library.
                    val created =
                        call(app, "/users", "POST", """{"username":"lia","password":"lia-password","role":"reader"}""")
                    assertTrue(created.statusCode() in 200..201, created.body().decodeToString())
                    val reader = TestSessions.signIn("http://127.0.0.1:${app.port}/api", "/auth/login", "lia", "lia-password")
                    assertEquals(403, call(app, "/$live", cookie = reader).statusCode())

                    // Saving the work captures nothing: the first display does.
                    val libraryId =
                        call(app, "/library/test.kotlin/9007199254740993", "PUT")
                            .tree()
                            .path("manga")
                            .path("libraryId")
                            .asString()
                    assertEquals(1, counter(stats, "thumbnails"))
                    val unversioned = thumbnailOf(call(app, "/library/entries/$libraryId"))
                    assertEquals("api/library/entries/$libraryId/chapters/chapter-1/thumbnail", unversioned)
                    val first = call(app, "/$unversioned", cookie = reader)
                    assertEquals(200, first.statusCode())
                    val etag = first.headers().firstValue("ETag").orElseThrow()
                    assertEquals(2, counter(stats, "thumbnails"))
                    val versioned = thumbnailOf(call(app, "/library/entries/$libraryId"))
                    assertEquals("$unversioned?v=${etag.trim('"')}", versioned)
                    val revalidated = call(app, "/$versioned", headers = mapOf("If-None-Match" to etag), cookie = reader)
                    assertEquals(304, revalidated.statusCode())
                    // Stored copies are served without asking the source again, even while it fails.
                    Files.writeString(control, """{"thumbnails":true,"thumbnailFails":true}""")
                    assertEquals(200, call(app, "/$versioned").statusCode())
                    assertEquals(2, counter(stats, "thumbnails"))

                    val usage = call(app, "/storage").tree()
                    val stored = usage.path("thumbnailsBytes").asLong()
                    assertTrue(stored > 0)
                    assertEquals(
                        usage.path("coversBytes").asLong() + stored + usage.path("chaptersBytes").asLong(),
                        usage.path("totalBytes").asLong(),
                    )
                    val deleted = call(app, "/storage/thumbnails/delete", "POST")
                    assertEquals(200, deleted.statusCode())
                    assertEquals(stored, deleted.tree().path("freedBytes").asLong())
                    val after = call(app, "/storage").tree()
                    assertEquals(0L, after.path("thumbnailsBytes").asLong())
                    assertEquals(usage.path("coversBytes").asLong(), after.path("coversBytes").asLong(), "covers stay")
                    assertFalse(thumbnailOf(call(app, "/library/entries/$libraryId")).contains("?v="))
                    // The next display stores it again under a content address.
                    Files.writeString(control, """{"thumbnails":true}""")
                    assertEquals(200, call(app, "/$unversioned").statusCode())
                    assertNotEquals(unversioned, thumbnailOf(call(app, "/library/entries/$libraryId")))
                }
        } finally {
            Files.deleteIfExists(control)
        }
    }
}
