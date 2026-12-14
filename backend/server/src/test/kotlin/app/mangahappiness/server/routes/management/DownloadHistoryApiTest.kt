package app.mangahappiness.server.routes.management

import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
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

/**
 * The download history over HTTP: paginated by the server, finished jobs deleted one by one or all at
 * once (curators and administrators), the snapshot with only unfinished jobs and the downloaded
 * chapters of a work for every role.
 */
@Timeout(120)
class DownloadHistoryApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()
    private val downloads by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath(NOFOLLOW_LINKS) }

    private fun start(): TestServer =
        TestServer.start(
            directory,
            properties =
                mapOf(
                    "manga.data-directory" to directory.resolve("business").toString(),
                    "manga.download-directory" to downloads.toString(),
                    "manga.scheduler-enabled" to "false",
                ),
        )

    private fun TestServer.call(
        path: String,
        cookie: String,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<ByteArray> {
        val builder =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .timeout(Duration.ofSeconds(60))
                .header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        val request = builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody()).build()
        return http.send(request, HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun HttpResponse<ByteArray>.tree(): JsonNode = TestJson.readTree(body())

    private fun TestServer.user(
        admin: String,
        name: String,
        role: String,
    ): String {
        val request =
            HttpRequest
                .newBuilder(URI("$base/api/users"))
                .header("Cookie", admin)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"username":"$name","password":"$name-password","role":"$role"}"""))
                .build()
        assertEquals(200, http.send(request, HttpResponse.BodyHandlers.ofByteArray()).statusCode())
        return TestSessions.signIn("$base/api", "/auth/login", name, "$name-password")
    }

    @Test
    fun `bulk actions affect the whole queue and leave terminal jobs unchanged`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val curator = app.user(admin, "curador", "curator")
            val reader = app.user(admin, "leitor", "reader")
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            seed.library.add(seed.snapshot("Work", "manga", (1..6).map { "ch$it" to "$it" }))
            seed.complete("done", "ch1", cbz = true, status = JobStatus.COMPLETED_WITH_WARNING)
            seed.complete("failed", "ch2", cbz = true, status = JobStatus.FAILED)
            seed.submit("manual", "ch3")
            seed.submit("automatic", "ch4", origin = JobOrigin.AUTOMATIC)
            seed.submit("stopped", "ch5")
            assertEquals(200, app.call("/api/downloads/stopped/cancel", curator, "POST").statusCode())

            fun bulk(
                action: String,
                cookie: String = curator,
            ) = app.call("/api/downloads/actions", cookie, "POST", """{"action":"$action"}""")

            assertEquals(403, bulk("pause", reader).statusCode())
            assertEquals(400, bulk("retry").statusCode())
            assertEquals(2, bulk("pause").tree().path("changed").asInt())
            assertEquals(0, bulk("pause").tree().path("changed").asInt())
            assertEquals(
                setOf(JobStatus.PAUSED),
                seed.queue
                    .unfinished()
                    .map { it.status }
                    .toSet(),
            )
            assertEquals(2, bulk("resume").tree().path("changed").asInt())
            assertEquals(
                setOf(JobStatus.QUEUED),
                seed.queue
                    .unfinished()
                    .map { it.status }
                    .toSet(),
            )
            assertEquals(2, bulk("cancel").tree().path("changed").asInt())
            seed.submit("later", "ch6")
            assertEquals(listOf("later"), seed.queue.unfinished().map { it.id })
            assertEquals(JobStatus.FAILED, seed.queue.job("failed")?.status)
            assertEquals(JobStatus.CANCELLED, seed.queue.job("stopped")?.status)
            assertEquals(JobStatus.COMPLETED_WITH_WARNING, seed.queue.job("done")?.status)
            assertNotNull(seed.downloaded.downloaded("done"))
        }
    }

    @Test
    fun `history hides jobs of NSFW works before paginating, with the status filter`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            val work = seed.library.add(seed.snapshot("Work", "manga", (1..3).map { "ch$it" to "$it" }))
            seed.complete("done", "ch1", cbz = true)
            seed.submit("waiting-2", "ch2")
            seed.submit("waiting-3", "ch3")

            fun total(query: String) =
                app
                    .call("/api/downloads/history?size=20$query", admin)
                    .tree()
                    .path("total")
                    .asInt()
            assertEquals(3, total("&hideNsfw=true"))
            val classified =
                app.call("/api/library/entries/${work.libraryId}/nsfw", admin, "PUT", """{"value":"YES","expected":"NO"}""")
            assertEquals(200, classified.statusCode(), String(classified.body()))
            assertEquals(0, total("&hideNsfw=true"))
            assertEquals(0, total("&hideNsfw=true&statuses=downloaded"))
            assertEquals(3, total("&hideNsfw=false"))
            assertEquals(1, total("&hideNsfw=false&statuses=downloaded"))
            assertTrue(
                app
                    .call("/api/downloads/history?size=20", admin)
                    .tree()
                    .path("jobs")
                    .all { it.path("nsfw").asBoolean() },
            )
        }
    }

    @Test
    fun `history finds a status match from a later unfiltered page`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            val chapters = (1..23).map { "ch$it" to "$it" }
            seed.library.add(seed.snapshot("Work", "manga", chapters))
            seed.complete("downloaded-first", "ch1", cbz = true, origin = JobOrigin.AUTOMATIC)
            (2..22).forEach { seed.submit("newer-$it", "ch$it") }

            val unfiltered = app.call("/api/downloads/history?size=20", admin).tree()
            assertEquals(22, unfiltered.path("total").asInt())
            assertFalse(unfiltered.path("jobs").any { it.path("id").asString() == "downloaded-first" })
            assertEquals(
                "downloaded-first",
                app
                    .call("/api/downloads/history?page=2&size=20", admin)
                    .tree()
                    .path("jobs")
                    .path(1)
                    .path("id")
                    .asString(),
            )
            val filtered = app.call("/api/downloads/history?size=20&statuses=downloaded", admin).tree()
            assertEquals(1, filtered.path("total").asInt())
            assertEquals(
                "downloaded-first",
                filtered
                    .path("jobs")
                    .single()
                    .path("id")
                    .asString(),
            )
            val manual = app.call("/api/downloads/history?size=20&statuses=downloaded&origin=MANUAL", admin).tree()
            assertEquals(0, manual.path("total").asInt())
            seed.complete("second-copy", "ch23", cbz = true)
            assertEquals(204, app.call("/api/downloads/downloaded-first", admin, "DELETE").statusCode())
            assertNotNull(seed.downloaded.downloaded("downloaded-first"))
            assertEquals(
                1,
                app
                    .call("/api/downloads/history?statuses=downloaded", admin)
                    .tree()
                    .path("total")
                    .asInt(),
            )
            val removed = checkNotNull(seed.downloaded.downloaded("second-copy"))
            assertTrue(seed.downloaded.delete(removed.id, removed.relativePath))
            assertEquals(
                0,
                app
                    .call("/api/downloads/history?statuses=downloaded", admin)
                    .tree()
                    .path("total")
                    .asInt(),
            )
        }
    }

    @Test
    fun `the history pages finished jobs, deletes them without touching downloaded chapters and keeps unfinished ones`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val curator = app.user(admin, "curadora", "curator")
            val reader = app.user(admin, "leitora", "reader")
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            seed.library.add(seed.snapshot("Work", "manga", listOf("ch3" to "3", "ch2" to "2", "ch1" to "1")))
            seed.complete("job-1", "ch1", cbz = false)
            seed.complete("job-2", "ch2", cbz = true, origin = JobOrigin.AUTOMATIC)
            seed.complete("job-3", "ch3", cbz = false, status = JobStatus.FAILED)
            seed.submit("job-4", "ch3")

            // Active, then successful by completion, then unsuccessful, with whole-queue counts.
            val first = app.call("/api/downloads/history?size=20", curator)
            assertEquals(200, first.statusCode())
            val page = first.tree()
            assertEquals(listOf("job-4", "job-2", "job-1", "job-3"), page.path("jobs").map { it.path("id").asString() })
            assertEquals(
                listOf(4, 1, 2, 0, 3),
                listOf("total", "unfinished", "completed", "waiting", "finished").map { page.path(it).asInt() },
            )
            assertEquals(
                "library/manga-Work-0123abcd/chapter-Chapter-job-1",
                page
                    .path("jobs")
                    .path(2)
                    .path("outputPath")
                    .asString(),
            )
            assertFalse(
                page
                    .path("jobs")
                    .path(2)
                    .path("outputRemoved")
                    .asBoolean(),
            )
            assertEquals(
                listOf("job-4"),
                app
                    .call("/api/downloads", curator)
                    .tree()
                    .path("jobs")
                    .map { it.path("id").asString() },
            )
            val automatic = app.call("/api/downloads/history?origin=AUTOMATIC", curator).tree()
            assertEquals(listOf("job-2"), automatic.path("jobs").map { it.path("id").asString() })
            assertEquals(1, automatic.path("total").asInt())
            assertEquals(4, automatic.path("finished").asInt() + automatic.path("unfinished").asInt())
            assertEquals(
                0,
                app
                    .call("/api/downloads/history?page=2&size=20", curator)
                    .tree()
                    .path("jobs")
                    .size(),
            )
            for (invalid in listOf("page=0", "size=10", "size=500", "origin=IMPORTED", "page=x")) {
                assertEquals(400, app.call("/api/downloads/history?$invalid", curator).statusCode(), invalid)
            }
            assertEquals(403, app.call("/api/downloads/history", reader).statusCode())

            // Removing one finished job keeps its downloaded chapter; an unfinished job cannot be removed.
            assertEquals(403, app.call("/api/downloads/job-1", reader, "DELETE").statusCode())
            assertEquals(204, app.call("/api/downloads/job-1", curator, "DELETE").statusCode())
            assertEquals(404, app.call("/api/downloads/job-1", curator).statusCode())
            assertNotNull(seed.downloaded.downloaded("job-1"))
            assertEquals(409, app.call("/api/downloads/job-4", curator, "DELETE").statusCode())
            assertEquals(404, app.call("/api/downloads/missing", curator, "DELETE").statusCode())

            // Redo replaces the failed job by a new one; the chapter is already being downloaded by job-4, so it is returned.
            val redo = app.call("/api/downloads/job-3/redo", curator, "POST")
            assertEquals(200, redo.statusCode(), String(redo.body()))
            assertEquals("job-4", redo.tree().path("id").asString())
            assertNotNull(seed.queue.job("job-3"))

            // Clearing the history removes every finished job and keeps the unfinished one.
            assertEquals(403, app.call("/api/downloads/history", reader, "DELETE").statusCode())
            val cleared = app.call("/api/downloads/history", curator, "DELETE")
            assertEquals(200, cleared.statusCode())
            assertEquals(2, cleared.tree().path("deleted").asInt())
            assertEquals(listOf("job-4"), seed.queue.jobs().map { it.id })
            assertEquals(setOf("job-1", "job-2"), seed.downloaded.all().mapTo(mutableSetOf()) { it.id })
        }
    }

    @Test
    fun `redo admits a new job for a cancelled download and every role reads the downloaded chapters of a work`() {
        start().use { app ->
            val admin = TestSessions.cookie(app)
            val curator = app.user(admin, "curadora", "curator")
            val reader = app.user(admin, "leitora", "reader")
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            val work = seed.library.add(seed.snapshot("Work", "manga", listOf("ch2" to "2", "ch1" to "1")))
            seed.complete("job-1", "ch1", cbz = false)
            seed.complete("job-2", "ch2", cbz = false, status = JobStatus.CANCELLED)

            val redo = app.call("/api/downloads/job-2/redo", curator, "POST")
            assertEquals(200, redo.statusCode(), String(redo.body()))
            val replacement = redo.tree().path("id").asString()
            assertTrue(replacement != "job-2")
            assertEquals("QUEUED", redo.tree().path("status").asString())
            assertNull(seed.queue.job("job-2"))
            assertEquals(
                listOf(replacement),
                app
                    .call("/api/downloads", curator)
                    .tree()
                    .path("jobs")
                    .map { it.path("id").asString() },
            )
            assertEquals(409, app.call("/api/downloads/$replacement/redo", curator, "POST").statusCode())

            for (cookie in listOf(reader, curator)) {
                val listed = app.call("/api/downloaded-chapters?sourceId=${ReadingLibraryFixture.SOURCE}&mangaId=manga", cookie)
                assertEquals(200, listed.statusCode())
                assertEquals("no-store", listed.headers().firstValue("Cache-Control").orElse(""))
                val single = listed.tree().path(0)
                assertEquals(
                    listOf("job-1", "ch1", "ch1"),
                    listOf("downloadId", "chapterId", "listedChapterId").map { single.path(it).asString() },
                )
                assertEquals(work.chapter("ch1")?.key, single.path("chapterKey").asString())
                assertFalse(single.path("previousVersion").asBoolean())
            }
            assertEquals(400, app.call("/api/downloaded-chapters?sourceId=x", reader).statusCode())
            // The work's details carry the downloaded chapter of each row, for deleting its files.
            val details = app.call("/api/library/entries/${work.libraryId}", reader).tree()
            val rows = details.path("chapters").associateBy { it.path("id").asString() }
            assertEquals("job-1", rows.getValue("ch1").path("downloadId").asString())
            assertTrue(rows.getValue("ch2").path("downloadId").isNull)
        }
    }
}
