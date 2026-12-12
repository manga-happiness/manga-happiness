package app.mangahappiness.server.routes.reader

import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestImageEngines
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
import java.util.concurrent.TimeUnit

/**
 * A chapter converted by the image conversion keeps its identity for the reader and the reading API;
 * one moved to the other container also keeps its content version and page ids.
 */
@Timeout(180)
class ReadingAfterConversionTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()
    private val downloads by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath() }

    private fun TestServer.call(
        path: String,
        cookie: String? = null,
        method: String = "GET",
        body: String? = null,
        key: String? = null,
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI(if (path.startsWith("http")) path else base + path)).timeout(Duration.ofSeconds(60))
        if (body != null) builder.header("Content-Type", "application/json")
        cookie?.let { builder.header("Cookie", it) }
        key?.let { builder.header("X-API-Key", it) }
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun HttpResponse<ByteArray>.tree(): JsonNode {
        assertEquals(true, statusCode() in 200..299, "${statusCode()} ${String(body())}")
        return TestJson.readTree(body())
    }

    @Test
    fun `Reading after the conversion - the reader reopens at page 7 and the reading API keeps the chapter id`() {
        TestServer.start(directory, downloads, images = TestImageEngines.using(TestImageEngines.HeaderOnly())).use { app ->
            val admin = TestSessions.signIn("${app.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val created =
                app
                    .call(
                        "/api/users",
                        admin,
                        "POST",
                        """{"username":"leitor","password":"leitor-password","role":"reader"}""",
                    ).tree()
            val readerId = created.path("id").asString()
            val reader = TestSessions.signIn("${app.base}/api", "/auth/login", "leitor", "leitor-password")
            val key =
                app
                    .call("/api/me/reading-api-keys", reader, "POST", """{"name":"Phone"}""")
                    .tree()
                    .path("secret")
                    .asString()
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            val work = seed.library.add(seed.snapshot("Work", "manga", listOf("ch1" to "1")))
            app.call("/api/me/library/entries", reader, "POST", """{"libraryIds":["${work.libraryId}"]}""")
            seed.complete("job-1", "ch1", cbz = false, imageCount = 8)

            // The reader stops on page 7.
            val position =
                """{"sourceId":"${ReadingLibraryFixture.SOURCE}","mangaId":"manga","chapterId":"ch1",""" +
                    """"sourcePage":6,"part":1,"imageIndex":6,"baseRevision":0}"""
            app.call("/api/me/reading-progress/position", reader, "PUT", position).tree()
            val api = "${app.base}/api/reading/v1/"
            val before =
                app
                    .call("${api}manga/${work.libraryId}/chapters", key = key)
                    .tree()
                    .path("items")
                    .path(0)
            val pagesBefore = app.call(URI(api).resolve(before.path("pagesUrl").asString()).toString(), key = key).tree()

            val conversion = app.components.chapterMaintenance.administration
            conversion.startImageFormat("JPEG", 80, emptyList(), null)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (app.get(ChapterMaintenanceStore::class.java).active() != null) {
                check(System.nanoTime() < deadline) { "the conversion did not finish" }
                Thread.sleep(20)
            }
            val finished = checkNotNull(conversion.overview().imageFormat).run
            assertEquals(ChapterMaintenanceState.COMPLETED, finished.state)
            assertEquals(1, finished.converted)

            // The saved position is untouched and the reopened chapter has the same pages, page 7 included.
            val progress =
                checkNotNull(
                    app
                        .get(
                            ReadingProgressStore::class.java,
                        ).chapter(readerId, ChapterIdentity(ReadingLibraryFixture.SOURCE, "manga", "ch1")),
                )
            assertEquals(listOf(6, 1, 6), progress.position?.let { listOf(it.sourcePage, it.part, it.imageIndex) })
            val opened =
                app.call("/api/reader/chapters?sourceId=${ReadingLibraryFixture.SOURCE}&mangaId=manga&chapterId=ch1", reader).tree()
            val images = opened.path("images")
            assertEquals((0 until 8).toList(), (0 until 8).map { images.path(it).path("sourcePage").asInt() })
            val readingId = opened.path("readingId").asString()
            val page7 = app.call("/api/reader/readings/$readingId/images/6", reader)
            assertEquals(200, page7.statusCode())
            assertEquals("image/jpeg", page7.headers().firstValue("Content-Type").orElse(""))

            // The reading API lists the same chapter, with the same id and the same pages, now under a
            // new content version and new page ids that describe the bytes it serves.
            val after =
                app
                    .call("${api}manga/${work.libraryId}/chapters", key = key)
                    .tree()
                    .path("items")
                    .path(0)
            assertEquals(before.path("id").asString(), after.path("id").asString())
            val pagesAfter = app.call(URI(api).resolve(after.path("pagesUrl").asString()).toString(), key = key).tree()
            assertEquals(pagesBefore.path("chapterId").asString(), pagesAfter.path("chapterId").asString())
            assertEquals(8, pagesAfter.path("pages").size())
            val versionBefore = pagesBefore.path("version").asString()
            val versionAfter = pagesAfter.path("version").asString()
            assertEquals(true, versionBefore.isNotEmpty() && versionAfter.isNotEmpty())
            assertNotEquals(versionBefore, versionAfter)
            assertNotEquals(
                pagesBefore
                    .path("pages")
                    .path(6)
                    .path("id")
                    .asString(),
                pagesAfter
                    .path("pages")
                    .path(6)
                    .path("id")
                    .asString(),
            )
            val image =
                app.call(
                    URI(api)
                        .resolve(
                            pagesAfter
                                .path("pages")
                                .path(6)
                                .path("url")
                                .asString(),
                        ).toString(),
                    key = key,
                )
            assertEquals(200, image.statusCode())
            assertEquals("image/jpeg", image.headers().firstValue("Content-Type").orElse(""))
        }
    }

    /** Runs the active maintenance run to its end and returns the run of [kind]. */
    private fun TestServer.finish(kind: ChapterMaintenanceKind) =
        run {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (get(ChapterMaintenanceStore::class.java).active() != null) {
                check(System.nanoTime() < deadline) { "the conversion did not finish" }
                Thread.sleep(20)
            }
            checkNotNull(
                components.chapterMaintenance.administration
                    .overview()
                    .of(kind),
            ).run
        }

    @Test
    fun `Chapter moved from folder to CBZ and back - same position, chapter id, version, page ids and page bytes`() {
        TestServer.start(directory, downloads, images = TestImageEngines.using(TestImageEngines.HeaderOnly())).use { app ->
            val admin = TestSessions.signIn("${app.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val readerId =
                app
                    .call("/api/users", admin, "POST", """{"username":"leitor","password":"leitor-password","role":"reader"}""")
                    .tree()
                    .path("id")
                    .asString()
            val reader = TestSessions.signIn("${app.base}/api", "/auth/login", "leitor", "leitor-password")
            val key =
                app
                    .call("/api/me/reading-api-keys", reader, "POST", """{"name":"Phone"}""")
                    .tree()
                    .path("secret")
                    .asString()
            val seed = ReadingLibraryFixture(app, downloads).also { it.install() }
            val work = seed.library.add(seed.snapshot("Work", "manga", listOf("ch1" to "1")))
            app.call("/api/me/library/entries", reader, "POST", """{"libraryIds":["${work.libraryId}"]}""")
            val images = seed.complete("job-1", "ch1", cbz = false, imageCount = 8)
            val position =
                """{"sourceId":"${ReadingLibraryFixture.SOURCE}","mangaId":"manga","chapterId":"ch1",""" +
                    """"sourcePage":6,"part":1,"imageIndex":6,"baseRevision":0}"""
            app.call("/api/me/reading-progress/position", reader, "PUT", position).tree()
            val api = "${app.base}/api/reading/v1/"

            fun listed() =
                app
                    .call("${api}manga/${work.libraryId}/chapters", key = key)
                    .tree()
                    .path("items")
                    .path(0)

            fun pages(chapter: JsonNode) = app.call(URI(api).resolve(chapter.path("pagesUrl").asString()).toString(), key = key).tree()

            fun ids(pages: JsonNode) =
                (0 until pages.path("pages").size()).map {
                    pages
                        .path("pages")
                        .path(it)
                        .path("id")
                        .asString()
                }
            val chapterBefore = listed()
            val pagesBefore = pages(chapterBefore)
            assertEquals(8, ids(pagesBefore).size)
            // A reader is in the chapter while it moves: its reading was opened from the folder.
            val opened =
                app.call("/api/reader/chapters?sourceId=${ReadingLibraryFixture.SOURCE}&mangaId=manga&chapterId=ch1", reader).tree()
            val readingId = opened.path("readingId").asString()
            assertArrayEquals(images[6], app.call("/api/reader/readings/$readingId/images/6", reader).body())
            val folder = checkNotNull(app.get(DownloadedChapterStore::class.java).downloaded("job-1"))

            val administration = app.components.chapterMaintenance.administration
            for (target in listOf(OutputFormat.CBZ, OutputFormat.FOLDER)) {
                administration.startContainer(target.name, emptyList(), null)
                val finished = app.finish(ChapterMaintenanceKind.CONTAINER)
                assertEquals(ChapterMaintenanceState.COMPLETED, finished.state)
                assertEquals(1, finished.converted, target.name)
                val moved = checkNotNull(app.get(DownloadedChapterStore::class.java).downloaded("job-1"))
                assertEquals(target, moved.format)
                val expected = if (target == OutputFormat.CBZ) "${folder.relativePath}.cbz" else folder.relativePath
                assertEquals(expected, moved.relativePath)
                // Only the new output is left, so every page below comes from it.
                assertTrue(Files.exists(downloads.resolve(moved.relativePath)))
                val other = if (target == OutputFormat.CBZ) folder.relativePath else "${folder.relativePath}.cbz"
                assertFalse(Files.exists(downloads.resolve(other)), "the old output is gone")

                // Reading during the swap: the next page of the reading opened before comes, with the same bytes, from the new output.
                val next = app.call("/api/reader/readings/$readingId/images/7", reader)
                assertEquals(200, next.statusCode())
                assertArrayEquals(images[7], next.body(), target.name)

                // Reading after the conversion: the saved position and the reopened chapter are unchanged.
                val progress =
                    checkNotNull(
                        app
                            .get(ReadingProgressStore::class.java)
                            .chapter(readerId, ChapterIdentity(ReadingLibraryFixture.SOURCE, "manga", "ch1")),
                    )
                assertEquals(listOf(6, 1, 6), progress.position?.let { listOf(it.sourcePage, it.part, it.imageIndex) })
                val reopened =
                    app.call("/api/reader/chapters?sourceId=${ReadingLibraryFixture.SOURCE}&mangaId=manga&chapterId=ch1", reader).tree()
                val reopenedId = reopened.path("readingId").asString()
                assertEquals(
                    (0 until 8).toList(),
                    (0 until 8).map {
                        reopened
                            .path("images")
                            .path(it)
                            .path("sourcePage")
                            .asInt()
                    },
                )
                assertArrayEquals(images[6], app.call("/api/reader/readings/$reopenedId/images/6", reader).body())

                // The reading API: the same chapter id, content version and page ids, and the same page bytes.
                val chapterAfter = listed()
                assertEquals(chapterBefore.path("id").asString(), chapterAfter.path("id").asString())
                val pagesAfter = pages(chapterAfter)
                assertEquals(pagesBefore.path("chapterId").asString(), pagesAfter.path("chapterId").asString())
                assertEquals(pagesBefore.path("version").asString(), pagesAfter.path("version").asString())
                assertEquals(ids(pagesBefore), ids(pagesAfter))
                val page =
                    app.call(
                        URI(api)
                            .resolve(
                                pagesBefore
                                    .path("pages")
                                    .path(6)
                                    .path("url")
                                    .asString(),
                            ).toString(),
                        key = key,
                    )
                assertEquals(200, page.statusCode())
                assertArrayEquals(images[6], page.body())
            }
        }
    }
}
