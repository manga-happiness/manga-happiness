package app.mangahappiness.server.routes.management

import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.ReadingLibraryFixture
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
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.time.Duration

/** The explicit SHA-256 check of a downloaded chapter: for curators, reporting without changing anything. */
@Timeout(120)
class DownloadedChapterVerificationApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()
    private val downloads by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath(NOFOLLOW_LINKS) }

    private fun TestServer.call(
        path: String,
        method: String = "GET",
        body: String? = null,
        cookie: String? = null,
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path")).timeout(Duration.ofSeconds(60))
        if (body != null) builder.header("Content-Type", "application/json")
        if (cookie != null) builder.header("Cookie", cookie)
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun HttpResponse<ByteArray>.tree(): JsonNode = TestJson.readTree(body())

    private fun TestServer.user(
        admin: String,
        name: String,
        role: String,
    ): String {
        val created = call("/api/users", "POST", """{"username":"$name","password":"$name-password","role":"$role"}""", admin)
        assertEquals(200, created.statusCode(), String(created.body()))
        return TestSessions.signIn("http://127.0.0.1:$port/api", "/auth/login", name, "$name-password")
    }

    @Test
    fun `a curator checks every SHA-256 of a downloaded chapter, which stays readable after a mismatch`() {
        TestServer
            .start(
                directory,
                properties =
                    mapOf(
                        "manga.data-directory" to directory.resolve("business").toString(),
                        "manga.download-directory" to downloads.toString(),
                        "manga.scheduler-enabled" to "false",
                    ),
            ).use { app ->
                val admin = TestSessions.signIn("http://127.0.0.1:${app.port}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
                val curator = app.user(admin, "curadora", "curator")
                val reader = app.user(admin, "leitor", "reader")
                val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
                seed.library.add(seed.snapshot("Work", "manga", listOf("ch1" to "1")))
                val pages = seed.complete("job-1", "ch1", cbz = false)
                val route = "/api/downloaded-chapters/job-1/verify"

                val verified = app.call(route, "POST", cookie = curator)
                assertEquals(200, verified.statusCode(), String(verified.body()))
                assertTrue(
                    verified
                        .headers()
                        .firstValue("Cache-Control")
                        .orElse("")
                        .contains("no-store"),
                )
                assertEquals("VERIFIED", verified.tree().path("status").asString())
                assertEquals(2, verified.tree().path("pageCount").asInt())
                assertEquals(0, verified.tree().path("mismatchedPages").size())
                assertFalse(verified.tree().path("metadataMismatch").asBoolean())

                // One byte of the first page changes: it is reported, and nothing else changes.
                val output = seed.output("job-1")
                val page = output.resolve("000000__000000.png")
                Files.write(page, pages.first().copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() })
                val mismatch = app.call(route, "POST", cookie = curator)
                assertEquals("MISMATCH", mismatch.tree().path("status").asString())
                assertEquals(
                    listOf(1),
                    (0 until mismatch.tree().path("mismatchedPages").size()).map {
                        mismatch
                            .tree()
                            .path("mismatchedPages")
                            .path(it)
                            .asInt()
                    },
                )
                assertTrue(Files.exists(output))
                assertEquals("job-1", seed.downloaded.downloaded("job-1")?.id)

                assertEquals(403, app.call(route, "POST", cookie = reader).statusCode())
                val unknown = app.call("/api/downloaded-chapters/unknown/verify", "POST", cookie = curator)
                assertEquals(404, unknown.statusCode())
                assertEquals("DOWNLOADED_CHAPTER_NOT_FOUND", unknown.tree().path("code").asString())
            }
    }
}
