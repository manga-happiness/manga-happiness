package app.mangahappiness.server.routes.readingapi

import app.mangahappiness.application.ImageEngineFailure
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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The reading API under the real-time conversion rules: the listed types and the content version
 * follow the rule for the reading API, pages are served in the listed type (or as stored when their
 * conversion fails), links of a previous list are stale, and every response stays `no-store`.
 */
@Timeout(120)
class ReadingApiConversionTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()
    private val downloads by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath() }

    private fun TestServer.call(
        path: String,
        cookie: String? = null,
        key: String? = null,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI(base + path)).timeout(Duration.ofSeconds(30))
        cookie?.let { builder.header("Cookie", it) }
        key?.let { builder.header("X-API-Key", it) }
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun HttpResponse<ByteArray>.tree(): JsonNode {
        assertEquals(200, statusCode(), String(body()))
        assertTrue(header("Cache-Control").contains("no-store"))
        return TestJson.readTree(body())
    }

    private fun HttpResponse<ByteArray>.header(name: String): String = headers().firstValue(name).orElse("")

    private fun JsonNode.pages(): List<JsonNode> = path("pages").toList()

    private fun JsonNode.types(): List<String> = pages().map { it.path("contentType").asString() }

    private fun sha256(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** The content version as computed before real-time conversions, with `:<token>` after each image in [tokens]. */
    private fun formula(
        downloadId: String,
        images: List<Triple<ByteArray, String, Pair<Int, Int>>>,
        tokens: List<String> = images.map { "" },
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("v2\u0000$downloadId".toByteArray())
        images.forEachIndexed { index, (bytes, type, size) ->
            val token = tokens[index].let { if (it.isEmpty()) "" else ":$it" }
            digest.update("\u0000${sha256(bytes)}:$type:${size.first}x${size.second}$token".toByteArray())
        }
        return HexFormat.of().formatHex(digest.digest()).take(16)
    }

    @Test
    fun `page types and versions follow the reading API rule, older links are stale and a failed conversion serves the stored page`() {
        val failing = AtomicBoolean(false)
        val engine =
            TestImageEngines.HeaderOnly(beforeRender = { _, _ ->
                if (failing.get()) throw ImageEngineFailure(ImageEngineFailure.FAILED)
            })
        TestServer.start(directory, downloads, images = TestImageEngines.using(engine)).use { app ->
            val admin = TestSessions.cookie(app)
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            val work = seed.library.add(seed.snapshot("Work", "manga", listOf("ch1" to "1", "ch2" to "2")))
            assertEquals(
                204,
                app.call("/api/me/library/entries", admin, method = "POST", body = """{"libraryIds":["${work.libraryId}"]}""").statusCode(),
            )
            val created = app.call("/api/me/reading-api-keys", admin, method = "POST", body = """{"name":"Reader app"}""")
            assertEquals(201, created.statusCode(), String(created.body()))
            val key = TestJson.readTree(created.body()).path("secret").asString()

            val webp = TestImages.webpHeader(30, 40)
            val png = ReadingLibraryFixture.png(50, 20)
            seed.complete("job-1", "ch1", cbz = true, pages = listOf("webp" to webp, "png" to png))
            val jpegs = listOf(TestImages.jpegHeader(30, 40), TestImages.jpegHeader(50, 20))
            seed.complete("job-2", "ch2", cbz = false, pages = jpegs.map { "jpg" to it })
            val chapters =
                app
                    .call("/api/reading/v1/manga/${work.libraryId}/chapters", key = key)
                    .tree()
                    .path("items")
                    .toList()
            val (mixedUrl, jpegUrl) = chapters.map { "/api/reading/v1/" + it.path("pagesUrl").asString() }

            fun page(
                list: JsonNode,
                index: Int,
            ) = app.call("/api/reading/v1/" + list.pages()[index].path("url").asString(), key = key)

            // Without rules: the stored types and the version from before real-time conversions.
            val plain = app.call(mixedUrl, key = key).tree()
            assertEquals(listOf("image/webp", "image/png"), plain.types())
            val stored = listOf(Triple(webp, "image/webp", 30 to 40), Triple(png, "image/png", 50 to 20))
            assertEquals(formula("job-1", stored), plain.path("version").asString())
            val original = page(plain, 0)
            assertEquals(200, original.statusCode())
            assertEquals("image/webp", original.header("Content-Type"))
            assertEquals("no-store", original.header("Cache-Control"))
            assertArrayEquals(webp, original.body())
            val jpegOnly = app.call(jpegUrl, key = key).tree()

            // A WebP to JPEG rule for the reading API.
            val rule =
                """{"enabled":true,"consumers":["READING_API"],"origin":"DOWNLOADED_ONLY","format":"JPEG","quality":90,"sourceFormats":["WEBP"]}"""
            val saved =
                app.call(
                    "/api/settings/real-time-conversion",
                    admin,
                    method = "PUT",
                    body = """{"revision":"0","slots":1,"rules":[$rule]}""",
                )
            assertEquals(200, saved.statusCode(), String(saved.body()))
            val converted = app.call(mixedUrl, key = key).tree()
            assertEquals(plain.path("chapterId").asString(), converted.path("chapterId").asString())
            assertNotEquals(plain.path("version").asString(), converted.path("version").asString())
            assertEquals(formula("job-1", stored, listOf("jpeg90", "")), converted.path("version").asString())
            assertEquals(listOf("image/jpeg", "image/png"), converted.types())
            assertEquals(listOf(30, 50), converted.pages().map { it.path("width").asInt() })
            assertEquals(0, engine.renders, "the list is announced without converting")
            // The chapter of JPEG pages is unchanged by a JPEG rule: same version and page ids.
            assertEquals(jpegOnly, app.call(jpegUrl, key = key).tree())

            val jpeg = page(converted, 0)
            assertEquals(200, jpeg.statusCode())
            assertEquals("image/jpeg", jpeg.header("Content-Type"))
            assertEquals("no-store", jpeg.header("Cache-Control"))
            assertArrayEquals(TestImages.jpegHeader(30, 40), jpeg.body())
            assertEquals(1, engine.renders)
            val kept = page(converted, 1)
            assertEquals("image/png", kept.header("Content-Type"))
            assertArrayEquals(png, kept.body())

            // A page of the list from before the rule is stale.
            val stale = page(plain, 0)
            assertEquals(410, stale.statusCode())
            assertEquals("no-store", stale.header("Cache-Control"))
            assertEquals("STALE_PAGE", TestJson.readTree(stale.body()).path("code").asString())

            // A failed conversion serves the stored page with its real type, under the same version.
            failing.set(true)
            val fallback = page(converted, 0)
            assertEquals(200, fallback.statusCode())
            assertEquals("image/webp", fallback.header("Content-Type"))
            assertEquals("no-store", fallback.header("Cache-Control"))
            assertArrayEquals(webp, fallback.body())
            assertEquals(
                converted.path("version").asString(),
                app
                    .call(mixedUrl, key = key)
                    .tree()
                    .path("version")
                    .asString(),
            )

            val conversions = directory.resolve("business").resolve("data").resolve("conversions")
            assertEquals(emptyList<Path>(), Files.list(conversions).use { it.toList() }, "no conversion file is left")
        }
    }
}
