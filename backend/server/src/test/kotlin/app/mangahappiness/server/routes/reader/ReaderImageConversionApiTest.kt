package app.mangahappiness.server.routes.reader

import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestImageEngines
import app.mangahappiness.server.testing.TestImages
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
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
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat

/**
 * The web reader under the real-time conversion rules: the listed types, the bytes, the ETag and the
 * reading id follow the effective rule, a page the browser holds is not converted again, and the
 * stored output is never touched.
 */
@Timeout(120)
class ReaderImageConversionApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()
    private val downloads by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath() }

    private fun TestServer.call(
        path: String,
        cookie: String,
        method: String = "GET",
        body: String? = null,
        ifNoneMatch: String? = null,
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI(base + path)).timeout(Duration.ofSeconds(30)).header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        ifNoneMatch?.let { builder.header("If-None-Match", it) }
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun HttpResponse<ByteArray>.tree(): JsonNode {
        assertEquals(200, statusCode(), String(body()))
        return TestJson.readTree(body())
    }

    private fun HttpResponse<ByteArray>.header(name: String): String = headers().firstValue(name).orElse("")

    private fun sha256(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    @Test
    fun `downloaded pages follow the web reader rule in their type, bytes, tag and reading id, and the output stays as stored`() {
        val engine = TestImageEngines.HeaderOnly()
        TestServer.start(directory, downloads, images = TestImageEngines.using(engine)).use { app ->
            val admin = TestSessions.cookie(app)
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            seed.library.add(seed.snapshot("Work", "manga", listOf("ch1" to "1")))
            val webp = TestImages.webpHeader(30, 40)
            val png = ReadingLibraryFixture.png(50, 20)
            seed.complete("job-1", "ch1", cbz = true, pages = listOf("webp" to webp, "png" to png))
            val output = seed.output("job-1")
            val stored = Files.readAllBytes(output)
            val chapter = "/api/reader/chapters?sourceId=${ReadingLibraryFixture.SOURCE}&mangaId=manga&chapterId=ch1"

            // Without rules: the stored type, bytes and tag, cached privately and validated by the tag.
            val plain = app.call(chapter, admin).tree()
            val plainId = plain.path("readingId").asString()
            assertEquals(listOf("image/webp", "image/png"), plain.path("images").toList().map { it.path("contentType").asString() })
            val original = app.call("/api/reader/readings/$plainId/images/0", admin)
            assertEquals(200, original.statusCode())
            assertEquals("image/webp", original.header("Content-Type"))
            assertArrayEquals(webp, original.body())
            val storedTag = "\"${sha256(webp)}\""
            assertEquals(storedTag, original.header("ETag"))
            assertEquals("max-age=31536000, private, immutable", original.header("Cache-Control"))
            val notModified = app.call("/api/reader/readings/$plainId/images/0", admin, ifNoneMatch = storedTag)
            assertEquals(304, notModified.statusCode())
            assertEquals(storedTag, notModified.header("ETag"))
            assertEquals(
                plainId,
                app
                    .call(chapter, admin)
                    .tree()
                    .path("readingId")
                    .asString(),
            )

            // A WebP to JPEG rule for the web reader.
            val rule =
                """{"enabled":true,"consumers":["WEB_READER"],"origin":"ALL","format":"JPEG","quality":90,"sourceFormats":["WEBP"]}"""
            val saved = app.call("/api/settings/real-time-conversion", admin, "PUT", """{"revision":"0","slots":1,"rules":[$rule]}""")
            assertEquals(200, saved.statusCode(), String(saved.body()))
            val converted = app.call(chapter, admin).tree()
            val convertedId = converted.path("readingId").asString()
            assertNotEquals(plainId, convertedId, "a new reading id, so no image cached under the old encoding is reused")
            assertEquals(listOf("image/jpeg", "image/png"), converted.path("images").toList().map { it.path("contentType").asString() })
            assertEquals(listOf(30, 50), converted.path("images").toList().map { it.path("width").asInt() })
            assertEquals(0, engine.renders, "the list is announced without converting")

            // The WebP tag the browser holds no longer matches: it receives the JPEG under a new tag.
            val jpeg = app.call("/api/reader/readings/$convertedId/images/0", admin, ifNoneMatch = storedTag)
            assertEquals(200, jpeg.statusCode())
            assertEquals("image/jpeg", jpeg.header("Content-Type"))
            assertArrayEquals(TestImages.jpegHeader(30, 40), jpeg.body())
            val convertedTag = "\"${sha256(webp)}.jpeg90\""
            assertEquals(convertedTag, jpeg.header("ETag"))
            assertEquals("max-age=31536000, private, immutable", jpeg.header("Cache-Control"))
            assertEquals(1, engine.renders)
            // Holding the JPEG answers 304 without converting it again.
            val held = app.call("/api/reader/readings/$convertedId/images/0", admin, ifNoneMatch = convertedTag)
            assertEquals(304, held.statusCode())
            assertEquals(convertedTag, held.header("ETag"))
            assertEquals(1, engine.renders)
            // The PNG page is outside the filter: as stored, with its own tag.
            val kept = app.call("/api/reader/readings/$convertedId/images/1", admin)
            assertEquals("image/png", kept.header("Content-Type"))
            assertArrayEquals(png, kept.body())
            assertEquals("\"${sha256(png)}\"", kept.header("ETag"))

            assertArrayEquals(stored, Files.readAllBytes(output), "the stored output is untouched")
            val conversions = directory.resolve("business").resolve("data").resolve("conversions")
            assertTrue(Files.isDirectory(conversions))
            assertEquals(emptyList<Path>(), Files.list(conversions).use { it.toList() }, "no conversion file is left")
        }
    }
}
