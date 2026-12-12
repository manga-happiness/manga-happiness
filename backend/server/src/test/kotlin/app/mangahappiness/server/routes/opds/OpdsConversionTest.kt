package app.mangahappiness.server.routes.opds

import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestImageEngines
import app.mangahappiness.server.testing.TestImages
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

/**
 * OPDS under the real-time conversion rules: the OPDS consumer converts stream pages, a new rule
 * makes older stream links stale, and "Converter também as imagens dentro do CBZ" decides whether a
 * whole CBZ is written with converted pages or sent as stored.
 */
@Timeout(120)
class OpdsConversionTest {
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
        key?.let { builder.header("Authorization", "Basic " + Base64.getEncoder().encodeToString("opds:$it".toByteArray())) }
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun links(
        feed: ByteArray,
        rel: String,
    ): List<String> = Regex("""<link rel="${Regex.escape(rel)}" href="([^"]+)"""").findAll(String(feed)).map { it.groupValues[1] }.toList()

    private fun entries(zip: ByteArray): List<Pair<String, ByteArray>> =
        ZipInputStream(ByteArrayInputStream(zip)).use { input ->
            generateSequence { input.nextEntry }.map { it.name to input.readAllBytes() }.toList()
        }

    @Test
    fun `the OPDS rule converts stream pages and, when checked, the pages inside whole CBZ files`() {
        val failing = AtomicBoolean(false)
        val engine =
            TestImageEngines.HeaderOnly(beforeRender = { _, _ ->
                if (failing.get()) throw ImageEngineFailure(ImageEngineFailure.FAILED)
            })
        TestServer.start(directory, downloads, images = TestImageEngines.using(engine)).use { app ->
            val admin = TestSessions.cookie(app)
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            val work = seed.library.add(seed.snapshot("Work", "manga", listOf("ch1" to "1")))
            val add = """{"libraryIds":["${work.libraryId}"]}"""
            assertEquals(204, app.call("/api/me/library/entries", admin, method = "POST", body = add).statusCode())
            val created = app.call("/api/me/reading-api-keys", admin, method = "POST", body = """{"name":"Tablet","scopes":["opds"]}""")
            val key = TestJson.readTree(created.body()).path("secret").asString()
            val webp = TestImages.webpHeader(30, 40)
            val png = ReadingLibraryFixture.png(50, 20)
            seed.complete("job-1", "ch1", cbz = true, pages = listOf("webp" to webp, "png" to png))
            val feedPath = "/api/opds/v1.2/works/${work.libraryId}"

            // Without a rule for OPDS: stored pages, and the stored CBZ as it is.
            val plain = app.call(feedPath, key = key).body()
            val plainStream = links(plain, "http://vaemendis.net/opds-pse/stream").single()
            assertTrue(String(plain).contains("""type="image/jpeg""""), "a WebP stream is announced as JPEG, as PSE allows")
            assertArrayEquals(webp, app.call(plainStream.replace("{pageNumber}", "0"), key = key).body())
            val file = links(plain, "http://opds-spec.org/acquisition").single()
            val stored = Files.readAllBytes(seed.output("job-1"))
            assertArrayEquals(stored, app.call(file, key = key).body())

            // A WebP to JPEG rule for OPDS only.
            val rule =
                """{"enabled":true,"consumers":["OPDS"],"origin":"DOWNLOADED_ONLY",""" +
                    """"format":"JPEG","quality":90,"sourceFormats":["WEBP"]}"""
            val saved =
                app.call(
                    "/api/settings/real-time-conversion",
                    admin,
                    method = "PUT",
                    body = """{"revision":"0","slots":1,"rules":[$rule]}""",
                )
            assertEquals(200, saved.statusCode(), String(saved.body()))
            val settings = TestJson.readTree(saved.body())
            assertTrue(settings.path("convertOpdsArchives").asBoolean())
            assertEquals(
                "OPDS",
                settings
                    .path("rules")
                    .path(0)
                    .path("consumers")
                    .path(0)
                    .asString(),
            )
            assertEquals(
                409,
                app
                    .call(
                        "/api/settings/real-time-conversion",
                        admin,
                        method = "PUT",
                        body = """{"revision":"0","slots":1,"rules":[]}""",
                    ).statusCode(),
            )

            assertEquals(404, app.call(plainStream.replace("{pageNumber}", "0"), key = key).statusCode(), "older stream links are stale")
            val converted = app.call(feedPath, key = key).body()
            val stream = links(converted, "http://vaemendis.net/opds-pse/stream").single()
            val page = app.call(stream.replace("{pageNumber}", "0"), key = key)
            assertEquals("image/jpeg", page.headers().firstValue("Content-Type").orElse(""))
            assertArrayEquals(TestImages.jpegHeader(30, 40), page.body())
            assertArrayEquals(png, app.call(stream.replace("{pageNumber}", "1"), key = key).body())

            // Checked: the CBZ is written with the converted page, without the stored length or manifest.
            val written = app.call(file, key = key)
            assertEquals(200, written.statusCode())
            assertFalse(written.headers().firstValue("Content-Length").isPresent)
            val pages = entries(written.body())
            assertEquals(listOf("000001__000001.jpg", "000002__000001.png"), pages.map { it.first })
            assertArrayEquals(TestImages.jpegHeader(30, 40), pages[0].second)
            assertArrayEquals(png, pages[1].second)

            // A page whose conversion fails goes into the CBZ as stored.
            failing.set(true)
            assertArrayEquals(webp, entries(app.call(file, key = key).body())[0].second)
            failing.set(false)

            // Unchecked: the stored CBZ goes as it is, while the stream keeps converting.
            val revision = settings.path("revision").asString()
            val unchecked =
                app.call(
                    "/api/settings/real-time-conversion",
                    admin,
                    method = "PUT",
                    body = """{"revision":"$revision","slots":1,"rules":[$rule],"convertOpdsArchives":false}""",
                )
            assertEquals(200, unchecked.statusCode(), String(unchecked.body()))
            assertFalse(TestJson.readTree(unchecked.body()).path("convertOpdsArchives").asBoolean())
            assertArrayEquals(stored, app.call(file, key = key).body())
            assertArrayEquals(TestImages.jpegHeader(30, 40), app.call(stream.replace("{pageNumber}", "0"), key = key).body())

            val conversions = directory.resolve("business").resolve("data").resolve("conversions")
            assertEquals(emptyList<Path>(), Files.list(conversions).use { it.toList() }, "no conversion file is left")
        }
    }
}
