package app.mangahappiness.server.routes.library

import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestImageEngines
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The chapter maintenance routes of the "Manutenção" tab (image format and container conversion):
 * administrators only, `no-store`, one run of any kind at a time, with typed 409 and 422 answers.
 */
@Timeout(120)
class ChapterMaintenanceApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()
    private val downloads: Path by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath() }

    private fun TestServer.call(
        path: String,
        cookie: String,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(URI("$base/api$path"))
                .timeout(Duration.ofSeconds(30))
                .header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.tree(status: Int): JsonNode {
        assertEquals(status, statusCode(), body())
        assertEquals("no-store", headers().firstValue("Cache-Control").orElse(""), "Cache-Control of ${uri()}")
        return TestJson.readTree(body())
    }

    private fun eventually(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "condition not reached" }
            Thread.sleep(20)
        }
    }

    private val empty = """{"imageFormat":null,"container":null}"""
    private val fields =
        listOf(
            "id",
            "kind",
            "format",
            "quality",
            "sourceFormats",
            "target",
            "categoryIds",
            "state",
            "total",
            "converted",
            "already",
            "failed",
            "remaining",
            "revision",
            "startedAt",
            "finishedAt",
            "requestedBy",
            "current",
        )

    @Test
    fun `administrators start, follow and cancel an image format run with typed failures`() {
        val rendering = CountDownLatch(1)
        // The first page waits until the run is cancelled, so the run stays active meanwhile.
        val engine =
            TestImageEngines.HeaderOnly { _, cancelled ->
                rendering.countDown()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
                while (!cancelled() && System.nanoTime() < deadline) Thread.sleep(5)
            }
        TestServer.start(directory, downloads, images = TestImageEngines.using(engine)).use { app ->
            val admin = TestSessions.cookie(app)
            val path = "/automation/chapter-maintenance"

            // Before the first run there is nothing to show or cancel.
            assertEquals(empty, app.call(path, admin).tree(200).toString())
            assertEquals(empty, app.call("$path/cancel", admin, "POST", "{}").tree(200).toString())

            // Invalid requests change nothing.
            for ((body, code) in listOf(
                """{"format":"JPEG","quality":0,"categoryIds":[]}""" to "INVALID_IMAGE_QUALITY",
                """{"format":"WEBP","quality":101,"categoryIds":[]}""" to "INVALID_IMAGE_QUALITY",
                // PNG has no quality; JPEG and WebP need one.
                """{"format":"PNG","quality":80,"categoryIds":[]}""" to "INVALID_IMAGE_QUALITY",
                """{"format":"JPEG","categoryIds":[]}""" to "INVALID_IMAGE_QUALITY",
                """{"format":"WEBP","quality":null}""" to "INVALID_IMAGE_QUALITY",
                """{"format":"TIFF","quality":80,"categoryIds":[]}""" to "INVALID_IMAGE_FORMAT",
                """{"format":"GIF"}""" to "INVALID_IMAGE_FORMAT",
                // Empty filter, or a filter naming an unknown or repeated format.
                """{"format":"JPEG","quality":80,"sourceFormats":[]}""" to "EMPTY_IMAGE_SOURCE_FORMATS",
                """{"format":"PNG","sourceFormats":[]}""" to "EMPTY_IMAGE_SOURCE_FORMATS",
                """{"format":"PNG","sourceFormats":["BMP"]}""" to "INVALID_IMAGE_SOURCE_FORMATS",
                """{"format":"PNG","sourceFormats":["WEBP","webp"]}""" to "INVALID_IMAGE_SOURCE_FORMATS",
                """{"format":"JPEG","quality":80,"categoryIds":["missing-category"]}""" to "CATEGORY_NOT_FOUND",
            )) {
                assertEquals(
                    code,
                    app
                        .call("$path/image-format", admin, "POST", body)
                        .tree(422)
                        .path("code")
                        .asString(),
                    body,
                )
            }
            assertEquals(empty, app.call(path, admin).tree(200).toString())

            val fixture = ReadingLibraryFixture(app, downloads).also { it.install() }
            fixture.complete("job-1", "chapter-1", cbz = false, imageCount = 3)
            val adminId =
                app
                    .get(UserStore::class.java)
                    .users()
                    .single { it.role == UserRole.ADMIN }
                    .id

            val started = app.call("$path/image-format", admin, "POST", """{"format":"jpeg","quality":80}""").tree(201)
            assertEquals(fields, started.propertyNames())
            assertEquals("IMAGE_FORMAT", started.path("kind").asString())
            assertEquals("JPEG", started.path("format").asString())
            assertEquals(80, started.path("quality").asInt())
            // Without a filter in the body the run converts from every format.
            assertEquals(listOf("AVIF", "GIF", "JPEG", "PNG", "WEBP"), started.path("sourceFormats").map { it.asString() })
            assertTrue(started.path("target").isNull)
            assertEquals(0, started.path("categoryIds").size())
            assertEquals("RUNNING", started.path("state").asString())
            assertEquals(
                listOf(1, 0, 0, 0, 1),
                listOf("total", "converted", "already", "failed", "remaining").map { started.path(it).asInt() },
            )
            assertTrue(started.path("revision").asLong() > 0)
            assertEquals("null", started.path("finishedAt").toString())
            assertEquals(adminId, started.path("requestedBy").asString())
            assertTrue(started.path("current").isNull)
            val id = started.path("id").asString()

            assertTrue(rendering.await(60, TimeUnit.SECONDS))
            // One maintenance at a time, of any kind.
            val busy = app.call("$path/image-format", admin, "POST", """{"format":"WEBP","quality":70,"categoryIds":[]}""")
            assertEquals("CONVERSION_ALREADY_RUNNING", busy.tree(409).path("code").asString())
            val other = app.call("$path/container", admin, "POST", """{"target":"CBZ","categoryIds":[]}""")
            assertEquals("CONVERSION_ALREADY_RUNNING", other.tree(409).path("code").asString())

            val overview = app.call(path, admin).tree(200)
            assertTrue(overview.path("container").isNull, "the refused container run was never recorded")
            val current = overview.path("imageFormat")
            assertEquals(id, current.path("id").asString())
            assertEquals("RUNNING", current.path("state").asString())
            // The chapter in progress: its first image of three is being rendered.
            assertEquals(
                """{"downloadId":"job-1","workTitle":"Work","chapterTitle":"Chapter","filesDone":0,"filesTotal":3}""",
                current.path("current").toString(),
            )

            val cancelling = app.call("$path/cancel", admin, "POST", "{}").tree(200).path("imageFormat")
            assertEquals(id, cancelling.path("id").asString())
            assertEquals("CANCELLING", cancelling.path("state").asString())
            eventually {
                app
                    .call(path, admin)
                    .tree(200)
                    .path("imageFormat")
                    .path("state")
                    .asString() == "CANCELLED"
            }
            // Cancelling again is harmless and answers the last runs.
            val again = app.call("$path/cancel", admin, "POST", "{}").tree(200)
            assertTrue(again.path("container").isNull)
            val last = again.path("imageFormat")
            assertEquals(listOf(id, "CANCELLED"), listOf(last.path("id").asString(), last.path("state").asString()))
            assertTrue(last.path("finishedAt").asLong() > 0)
            assertEquals(1, last.path("remaining").asInt())
            // No chapter in progress once the run ended.
            assertTrue(last.path("current").isNull)
        }
    }

    @Test
    fun `PNG run - started without a quality and with its filter, shown with format and filter and no quality`() {
        TestServer.start(directory, downloads).use { app ->
            val admin = TestSessions.cookie(app)
            val path = "/automation/chapter-maintenance"
            val body = """{"format":"png","sourceFormats":["WEBP","AVIF"],"categoryIds":[]}"""
            val started = app.call("$path/image-format", admin, "POST", body).tree(201)
            assertEquals(fields, started.propertyNames())
            assertEquals("PNG", started.path("format").asString())
            assertTrue(started.path("quality").isNull, started.toString())
            assertEquals(listOf("AVIF", "WEBP"), started.path("sourceFormats").map { it.asString() })
            // Without downloaded chapters the run ends at once; the last run keeps its format and filter.
            eventually {
                app
                    .call(path, admin)
                    .tree(200)
                    .path("imageFormat")
                    .path("state")
                    .asString() == "COMPLETED"
            }
            val last = app.call(path, admin).tree(200).path("imageFormat")
            assertEquals(started.path("id").asString(), last.path("id").asString())
            assertEquals("PNG", last.path("format").asString())
            assertTrue(last.path("quality").isNull)
            assertEquals(listOf("AVIF", "WEBP"), last.path("sourceFormats").map { it.asString() })
        }
    }

    @Test
    fun `administrators start and cancel a container run, refused while it holds the single maintenance slot`() {
        TestServer.start(directory, downloads).use { app ->
            val admin = TestSessions.cookie(app)
            val path = "/automation/chapter-maintenance"
            for ((body, code) in listOf(
                """{"target":"ZIP","categoryIds":[]}""" to "INVALID_CONTAINER_TARGET",
                """{"target":"","categoryIds":[]}""" to "INVALID_CONTAINER_TARGET",
                """{"target":"CBZ","categoryIds":["missing-category"]}""" to "CATEGORY_NOT_FOUND",
            )) {
                assertEquals(
                    code,
                    app
                        .call("$path/container", admin, "POST", body)
                        .tree(422)
                        .path("code")
                        .asString(),
                    body,
                )
            }
            assertEquals(empty, app.call(path, admin).tree(200).toString())

            val fixture = ReadingLibraryFixture(app, downloads).also { it.install() }
            fixture.complete("job-1", "chapter-1", cbz = false, imageCount = 3)
            // The worker cannot swap the chapter in while this test holds its guard: the run stays active.
            val guard = app.components.downloads.chapterGuard
            val release = CountDownLatch(1)
            val holding = CountDownLatch(1)
            val holder =
                Thread {
                    guard.locked("job-1") {
                        holding.countDown()
                        release.await(60, TimeUnit.SECONDS)
                    }
                }.also(Thread::start)
            assertTrue(holding.await(60, TimeUnit.SECONDS))
            try {
                val started = app.call("$path/container", admin, "POST", """{"target":"cbz"}""").tree(201)
                assertEquals(fields, started.propertyNames())
                assertEquals("CONTAINER", started.path("kind").asString())
                assertEquals("CBZ", started.path("target").asString())
                assertTrue(started.path("format").isNull && started.path("quality").isNull && started.path("sourceFormats").isNull)
                assertEquals("RUNNING", started.path("state").asString())
                assertEquals(1, started.path("total").asInt())
                val id = started.path("id").asString()

                for ((route, body) in listOf(
                    "container" to """{"target":"FOLDER","categoryIds":[]}""",
                    "image-format" to """{"format":"WEBP","quality":70,"categoryIds":[]}""",
                )) {
                    val busy = app.call("$path/$route", admin, "POST", body)
                    assertEquals("CONVERSION_ALREADY_RUNNING", busy.tree(409).path("code").asString(), route)
                }
                eventually {
                    app
                        .call(path, admin)
                        .tree(200)
                        .path("container")
                        .path("current")
                        .path("downloadId")
                        .asString() == "job-1"
                }
                val overview = app.call(path, admin).tree(200)
                assertTrue(overview.path("imageFormat").isNull)
                assertEquals(id, overview.path("container").path("id").asString())
                assertEquals(
                    3,
                    overview
                        .path("container")
                        .path("current")
                        .path("filesTotal")
                        .asInt(),
                )

                val cancelling = app.call("$path/cancel", admin, "POST", "{}").tree(200).path("container")
                assertEquals(listOf(id, "CANCELLING"), listOf(cancelling.path("id").asString(), cancelling.path("state").asString()))
            } finally {
                release.countDown()
                holder.join(60_000)
            }
            eventually {
                app
                    .call(path, admin)
                    .tree(200)
                    .path("container")
                    .path("state")
                    .asString() == "CANCELLED"
            }
            val last = app.call(path, admin).tree(200).path("container")
            assertEquals(listOf(0, 1), listOf(last.path("converted").asInt(), last.path("remaining").asInt()))
            assertTrue(last.path("current").isNull)
            // The chapter in progress kept its folder.
            assertTrue(Files.isDirectory(fixture.output("job-1")))
        }
    }

    @Test
    fun `readers and curators cannot read, start or cancel any maintenance`() {
        TestServer.start(directory, downloads).use { app ->
            val admin = TestSessions.cookie(app)
            val path = "/automation/chapter-maintenance"
            for (role in listOf("reader", "curator")) {
                val body = """{"username":"%s","password":"test-password","role":"%s"}""".format(role, role)
                assertEquals(200, app.call("/users", admin, "POST", body).statusCode())
                val cookie = TestSessions.signIn(app.base + "/api", "/auth/login", role, "test-password")
                assertEquals(403, app.call(path, cookie).statusCode(), role)
                assertEquals(403, app.call("$path/image-format", cookie, "POST", """{"format":"WEBP","quality":80}""").statusCode(), role)
                val png = """{"format":"PNG","sourceFormats":["WEBP"]}"""
                assertEquals(403, app.call("$path/image-format", cookie, "POST", png).statusCode(), role)
                assertEquals(403, app.call("$path/container", cookie, "POST", """{"target":"CBZ"}""").statusCode(), role)
                assertEquals(403, app.call("$path/cancel", cookie, "POST", "{}").statusCode(), role)
            }
            assertEquals(empty, app.call(path, admin).tree(200).toString())
        }
    }
}
