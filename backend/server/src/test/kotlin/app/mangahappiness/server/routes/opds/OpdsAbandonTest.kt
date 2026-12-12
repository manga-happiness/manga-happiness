package app.mangahappiness.server.routes.opds

import app.mangahappiness.application.services.ReadingProgressService
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestImageEngines
import app.mangahappiness.server.testing.TestImages
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * OPDS clients that give up in the middle: a page or a whole CBZ whose client closes the connection
 * while a page is being converted. Nothing converted is left on the server, a CBZ that never reached
 * its end never marks the chapter read, and the server keeps serving afterwards.
 */
@Timeout(120)
class OpdsAbandonTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()
    private val downloads by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath() }

    /** A render blocked until the test releases it, so the client can leave while a page converts. */
    private class HeldRenders(
        private val held: Int,
    ) {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)

        fun before(call: Int) {
            if (call != held) return
            started.countDown()
            check(release.await(60, TimeUnit.SECONDS)) { "the test never released the render" }
        }
    }

    private class Library(
        val app: TestServer,
        val key: String,
        val userId: String,
        val feed: String,
    )

    private fun TestServer.call(
        path: String,
        cookie: String? = null,
        key: String? = null,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI(base + path)).timeout(Duration.ofSeconds(30))
        cookie?.let { builder.header("Cookie", it) }
        key?.let { builder.header("Authorization", basic(it)) }
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun basic(key: String) = "Basic " + Base64.getEncoder().encodeToString("opds:$key".toByteArray())

    /** Sends [path] on a raw connection, waits for [started] and closes the connection, as a client that gives up. */
    private fun TestServer.abandon(
        path: String,
        key: String,
        started: CountDownLatch,
    ) {
        Socket("127.0.0.1", port).use { socket ->
            val request = "GET $path HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: ${basic(key)}\r\n\r\n"
            socket.getOutputStream().write(request.toByteArray())
            socket.getOutputStream().flush()
            assertTrue(started.await(20, TimeUnit.SECONDS), "the page conversion must start")
        }
    }

    private fun links(
        feed: ByteArray,
        rel: String,
    ): List<String> = Regex("""<link rel="${Regex.escape(rel)}" href="([^"]+)"""").findAll(String(feed)).map { it.groupValues[1] }.toList()

    private fun eventually(
        message: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!condition()) {
            check(System.nanoTime() < deadline) { message }
            Thread.sleep(25)
        }
    }

    private companion object {
        /** Far more than the socket buffers of both ends hold. */
        const val LARGE_PAGE = 64 * 1024 * 1024
        const val BEGINNING = 4096
    }

    private fun conversions(): List<Path> =
        directory.resolve("business").resolve("data").resolve("conversions").let { folder ->
            if (Files.isDirectory(folder)) Files.list(folder).use { it.toList() } else emptyList()
        }

    /**
     * A work with one CBZ chapter of [pages] (three WebP pages by default) in the owner's library, a
     * key with [options], and a WebP to JPEG rule for OPDS with one conversion slot.
     */
    private fun library(
        app: TestServer,
        options: String,
        pages: List<Pair<String, ByteArray>> = List(3) { index -> "webp" to TestImages.webpHeader(30 + index, 40) },
    ): Library {
        val admin = TestSessions.cookie(app)
        val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
        val work = seed.library.add(seed.snapshot("Work", "manga", listOf("ch1" to "1")))
        val add = """{"libraryIds":["${work.libraryId}"]}"""
        assertEquals(204, app.call("/api/me/library/entries", admin, method = "POST", body = add).statusCode())
        val created = app.call("/api/me/reading-api-keys", admin, method = "POST", body = """{"name":"Tablet","scopes":["opds"]}""")
        val tree = TestJson.readTree(created.body())
        val keyId = tree.path("key").path("id").asString()
        val saved = app.call("/api/me/reading-api-keys/$keyId/opds", admin, method = "PUT", body = options)
        assertEquals(200, saved.statusCode(), String(saved.body()))
        seed.complete("job-1", "ch1", cbz = true, pages = pages)
        val rule =
            """{"enabled":true,"consumers":["OPDS"],"origin":"DOWNLOADED_ONLY",""" +
                """"format":"JPEG","quality":90,"sourceFormats":["WEBP"]}"""
        val rules =
            app.call(
                "/api/settings/real-time-conversion",
                admin,
                method = "PUT",
                body = """{"revision":"0","slots":1,"rules":[$rule]}""",
            )
        assertEquals(200, rules.statusCode(), String(rules.body()))
        val me = TestJson.readTree(app.call("/api/me", admin).body())
        return Library(app, tree.path("secret").asString(), me.path("id").asString(), "/api/opds/v1.2/works/${work.libraryId}")
    }

    private fun state(library: Library): ReadingState? =
        library.app
            .get(ReadingProgressService::class.java)
            .chapter(library.userId, ChapterIdentity(ReadingLibraryFixture.SOURCE, "manga", "ch1"))
            ?.state

    @Test
    fun `a client that leaves a converted CBZ in the middle never marks the chapter read and leaves no file`() {
        val engine = TestImageEngines.HeaderOnly()
        TestServer.start(directory, downloads, images = TestImageEngines.using(engine)).use { app ->
            val options =
                """{"recordProgress":false,"markReadOnDownload":true,"titleState":true,"cbzMediaType":"modern","automations":[]}"""
            // A converted first page, then a page far larger than the socket buffers, so the server is
            // still writing the CBZ when the client goes away.
            val large = ReadingLibraryFixture.png(50, 20) + ByteArray(LARGE_PAGE) { (it % 251).toByte() }
            val library = library(app, options, listOf("webp" to TestImages.webpHeader(30, 40), "png" to large))
            val file = links(app.call(library.feed, key = library.key).body(), "http://opds-spec.org/acquisition").single()

            Socket("127.0.0.1", app.port).use { socket ->
                val request = "GET $file HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: ${basic(library.key)}\r\n\r\n"
                socket.getOutputStream().write(request.toByteArray())
                socket.getOutputStream().flush()
                // The first bytes arrive, then the client gives up.
                assertEquals(BEGINNING, socket.getInputStream().readNBytes(BEGINNING).size)
            }
            eventually("no conversion file may be left") { conversions().isEmpty() }
            Thread.sleep(2_000)
            assertNotEquals(ReadingState.READ, state(library), "a CBZ that never reached its end does not mark the chapter read")
            assertEquals(1, engine.renders, "only the first page was converted")

            // The server keeps serving: the next whole download marks it read.
            val whole = app.call(file, key = library.key)
            assertEquals(200, whole.statusCode())
            assertTrue(whole.body().size > LARGE_PAGE)
            eventually("the whole download marks the chapter read") { state(library) == ReadingState.READ }
            assertTrue(conversions().isEmpty())
        }
    }

    @Test
    fun `a client that leaves while a stream page converts leaves no file and the stream goes on`() {
        val held = HeldRenders(1)
        val engine = TestImageEngines.HeaderOnly(beforeRender = { call, _ -> held.before(call) })
        TestServer.start(directory, downloads, images = TestImageEngines.using(engine)).use { app ->
            val options =
                """{"recordProgress":true,"markReadOnDownload":false,"titleState":true,"cbzMediaType":"modern","automations":[]}"""
            val library = library(app, options)
            val stream = links(app.call(library.feed, key = library.key).body(), "http://vaemendis.net/opds-pse/stream").single()

            app.abandon(stream.replace("{pageNumber}", "1"), library.key, held.started)
            held.release.countDown()
            eventually("no conversion file may be left") { conversions().isEmpty() }

            // The client comes back: the stream serves the next page converted.
            val next = app.call(stream.replace("{pageNumber}", "2"), key = library.key)
            assertEquals(200, next.statusCode())
            assertEquals("image/jpeg", next.headers().firstValue("Content-Type").orElse(""))
            assertEquals(ReadingState.READ, state(library), "the last page completes the chapter")
            assertTrue(conversions().isEmpty())
        }
    }
}
