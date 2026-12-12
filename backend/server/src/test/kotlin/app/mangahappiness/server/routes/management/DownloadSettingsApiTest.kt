package app.mangahappiness.server.routes.management

import app.mangahappiness.server.testing.JsonNode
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
import java.nio.file.Path
import java.time.Duration

/** The download settings over HTTP, with how saved chapter images are converted (administrators only). */
@Timeout(120)
class DownloadSettingsApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()

    private fun TestServer.call(
        path: String,
        cookie: String,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI(base + path)).timeout(Duration.ofSeconds(60)).header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.tree(): JsonNode = TestJson.readTree(body())

    /** A settings body; [sources] is the raw JSON of `sourceFormats`, left out when null. */
    private fun settings(
        format: String?,
        quality: Int?,
        sources: String? = null,
    ): String {
        val image =
            """"imageFormat":${format?.let { "\"$it\"" } ?: "null"}""" + (quality?.let { ""","imageQuality":$it""" } ?: "") +
                (sources?.let { ""","sourceFormats":$it""" } ?: "")
        return """{"maxSources":2,"maxPages":4,"splitTargetHeightPx":4096,"saveAsCbz":true,"splitTallImages":true,$image}"""
    }

    private fun assertImage(
        response: HttpResponse<String>,
        format: String?,
        quality: Int,
        sources: List<String> = ALL_FORMATS,
    ) {
        assertEquals(200, response.statusCode(), response.body())
        val tree = response.tree()
        assertTrue(tree.has("imageFormat"), response.body())
        assertEquals(format, tree.path("imageFormat").takeUnless { it.isNull }?.asString(), response.body())
        assertEquals(quality, tree.path("imageQuality").asInt(), response.body())
        assertEquals(sources, tree.path("sourceFormats").map { it.asString() }, response.body())
    }

    @Test
    fun `administrators read and save the image conversion with validation codes`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            // By default nothing is converted, and the quality is 100.
            val defaults = app.call("/api/settings", admin)
            assertImage(defaults, null, 100)
            assertTrue(defaults.body().contains("\"imageFormat\":null"), defaults.body())

            assertImage(app.call("/api/settings", admin, "PUT", settings("JPEG", 90)), "JPEG", 90)
            assertImage(app.call("/api/settings", admin), "JPEG", 90)
            assertImage(app.call("/api/settings", admin, "PUT", settings("WEBP", 100)), "WEBP", 100)
            assertImage(app.call("/api/settings", admin), "WEBP", 100)
            // "Do not convert" keeps the chosen quality for the screen.
            assertImage(app.call("/api/settings", admin, "PUT", settings(null, 70)), null, 70)
            assertImage(app.call("/api/settings", admin), null, 70)
            // A body without a quality saves 100.
            assertImage(app.call("/api/settings", admin, "PUT", settings(null, null)), null, 100)

            val invalid =
                listOf(
                    settings("png", 90) to "INVALID_IMAGE_FORMAT",
                    settings("GIF", 90) to "INVALID_IMAGE_FORMAT",
                    settings("AVIF", 90) to "INVALID_IMAGE_FORMAT",
                    settings("jpeg", 90) to "INVALID_IMAGE_FORMAT",
                    settings("JPEG", 0) to "INVALID_IMAGE_QUALITY",
                    settings("WEBP", 101) to "INVALID_IMAGE_QUALITY",
                    settings(null, 0) to "INVALID_IMAGE_QUALITY",
                    settings(null, 101) to "INVALID_IMAGE_QUALITY",
                    settings("PNG", 0) to "INVALID_IMAGE_QUALITY",
                    // Empty filter: refused with a conversion, whatever the target.
                    settings("JPEG", 90, "[]") to "EMPTY_IMAGE_SOURCE_FORMATS",
                    settings("WEBP", 90, "[]") to "EMPTY_IMAGE_SOURCE_FORMATS",
                    settings("PNG", 90, "[]") to "EMPTY_IMAGE_SOURCE_FORMATS",
                    settings("JPEG", 90, """["BMP"]""") to "INVALID_IMAGE_SOURCE_FORMATS",
                    settings("JPEG", 90, """["webp"]""") to "INVALID_IMAGE_SOURCE_FORMATS",
                    settings("JPEG", 90, """["WEBP","WEBP"]""") to "INVALID_IMAGE_SOURCE_FORMATS",
                    settings(null, 90, """["BMP"]""") to "INVALID_IMAGE_SOURCE_FORMATS",
                )
            invalid.forEach { (body, code) ->
                val refused = app.call("/api/settings", admin, "PUT", body)
                assertEquals(422, refused.statusCode(), body)
                assertEquals(code, refused.tree().path("code").asString(), body)
            }
            // Nothing refused was saved.
            assertImage(app.call("/api/settings", admin), null, 100)
        }
    }

    @Test
    fun `administrators save PNG without using the quality and the filter of the formats to convert from`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            // PNG selected: the quality stays the number the screen keeps, PNG writes without it.
            assertImage(app.call("/api/settings", admin, "PUT", settings("PNG", 85)), "PNG", 85)
            assertImage(app.call("/api/settings", admin), "PNG", 85)
            // Choice survives restart: JPEG 90 converting only from WebP and AVIF, answered in canonical order.
            val filtered = app.call("/api/settings", admin, "PUT", settings("JPEG", 90, """["WEBP","AVIF"]"""))
            assertImage(filtered, "JPEG", 90, listOf("AVIF", "WEBP"))
            assertImage(app.call("/api/settings", admin), "JPEG", 90, listOf("AVIF", "WEBP"))
            // "Do not convert" keeps the filter for the screen, an empty one included.
            assertImage(app.call("/api/settings", admin, "PUT", settings(null, 90, """["GIF"]""")), null, 90, listOf("GIF"))
            assertImage(app.call("/api/settings", admin, "PUT", settings(null, 90, "[]")), null, 90, emptyList())
            // Empty filter with a conversion: refused, the previous choice still applies.
            val empty = app.call("/api/settings", admin, "PUT", settings("WEBP", 80, "[]"))
            assertEquals(422, empty.statusCode(), empty.body())
            assertEquals("EMPTY_IMAGE_SOURCE_FORMATS", empty.tree().path("code").asString())
            assertImage(app.call("/api/settings", admin), null, 90, emptyList())
            // A body without a filter converts from every format.
            assertImage(app.call("/api/settings", admin, "PUT", settings("WEBP", 80)), "WEBP", 80)
            val every = ALL_FORMATS.reversed().joinToString(",", "[", "]") { "\"$it\"" }
            assertImage(app.call("/api/settings", admin, "PUT", settings("PNG", 80, every)), "PNG", 80)
        }
    }

    @Test
    fun `curators and readers can neither read nor save the download settings`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            listOf("curator", "reader").forEach { role ->
                val created =
                    app.call("/api/users", admin, "POST", """{"username":"$role-user","password":"$role-password","role":"$role"}""")
                assertEquals(200, created.statusCode(), created.body())
                val cookie = TestSessions.signIn("${app.base}/api", "/auth/login", "$role-user", "$role-password")
                assertEquals(403, app.call("/api/settings", cookie).statusCode(), role)
                assertEquals(403, app.call("/api/settings", cookie, "PUT", settings("JPEG", 90)).statusCode(), role)
            }
            assertImage(app.call("/api/settings", admin), null, 100)
        }
    }

    private companion object {
        val ALL_FORMATS = listOf("AVIF", "GIF", "JPEG", "PNG", "WEBP")
    }
}
