package app.mangahappiness.server.routes.reader

import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.server.http.query
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.RunnerFixture
import app.mangahappiness.server.testing.TestImages
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import app.mangahappiness.server.testing.registerDownload
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/** Readers search, open online and downloaded chapters through the controlled runner, and nothing else. */
@Timeout(120)
class ReaderApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson
    private val http = HttpClient.newHttpClient()

    private fun TestServer.call(
        path: String,
        cookie: String,
        method: String = "GET",
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<ByteArray> {
        val builder =
            HttpRequest
                .newBuilder(URI("http://127.0.0.1:$port/api$path"))
                .timeout(Duration.ofSeconds(30))
                .header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        headers.forEach(builder::header)
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun HttpResponse<ByteArray>.tree(): JsonNode = json.readTree(body())

    private fun HttpResponse<ByteArray>.cache(): String = headers().firstValue("Cache-Control").orElse("")

    @Test
    fun `fixture downloads in both formats carry ComicInfo and open through both reading APIs`() {
        val control = Files.writeString(directory.resolve("control.json"), """{"chapterCount":2,"readerImages":true}""")
        val data = directory.resolve("business")
        val downloads = directory.resolve("downloads")
        TestServer.start(directory, downloads, mapOf("manga.data-directory" to data.toString())).use { app ->
            RunnerFixture.install(app, data, control)
            val admin = TestSessions.signIn("http://127.0.0.1:${app.port}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val source = "test.kotlin"
            val manga = "9007199254740993"
            assertEquals(200, app.call("/catalog/$source/search", admin, "POST", """{"query":"Wire"}""").statusCode())
            assertEquals(200, app.call("/catalog/$source/$manga/details", admin, "POST").statusCode())
            assertEquals(200, app.call("/library/$source/$manga", admin, "PUT").statusCode())
            val work = app.get<app.mangahappiness.application.repositories.LibraryRepository>().library().single()
            val libraryId = work.libraryId
            assertEquals(204, app.call("/me/library/entries", admin, "POST", """{"libraryIds":["$libraryId"]}""").statusCode())
            val key =
                app
                    .call("/me/reading-api-keys", admin, "POST", """{"name":"ComicInfo"}""")
                    .tree()
                    .path("secret")
                    .asString()
            val headers = mapOf("X-API-Key" to key)
            val queue = app.get<QueueStore>()
            val downloaded = app.get<app.mangahappiness.application.stores.DownloadedChapterStore>()
            val results =
                listOf(true, false)
                    .mapIndexed { index, cbz ->
                        val number = (index + 1).toString()
                        val chapter = "chapter-$number"
                        val settings =
                            """{"maxSources":2,"maxPages":4,"splitTargetHeightPx":4096,"saveAsCbz":$cbz,"splitTallImages":false}"""
                        assertEquals(200, app.call("/settings", admin, "PUT", settings).statusCode())
                        val request =
                            """{"sourceId":"$source","mangaId":"$manga","chapterIds":["$chapter"],""" +
                                """"libraryId":"$libraryId","expectedBindingRevision":${work.bindingRevision}}"""
                        val submitted = app.call("/downloads", admin, "POST", request)
                        assertEquals(200, submitted.statusCode(), String(submitted.body()))
                        val jobId =
                            submitted
                                .tree()
                                .path(0)
                                .path("id")
                                .asString()
                        eventually("download $chapter must complete") {
                            app.components.downloads.coordinator
                                .tick()
                            app.components.downloads.processing
                                .tick()
                            val job = checkNotNull(queue.job(jobId))
                            check(job.status != JobStatus.FAILED) { job.errorCode.orEmpty() }
                            job.status == JobStatus.COMPLETED
                        }
                        val result = checkNotNull(downloaded.downloaded(jobId))
                        assertEquals(cbz, result.cbz)
                        val path = downloads.resolve(result.relativePath)
                        val xml =
                            if (cbz) {
                                ZipFile(path.toFile()).use { zip ->
                                    zip.getInputStream(zip.getEntry("ComicInfo.xml")).use { it.readAllBytes() }
                                }
                            } else {
                                Files.readAllBytes(path.resolve("ComicInfo.xml"))
                            }
                        val document = DocumentBuilderFactory.newDefaultNSInstance().newDocumentBuilder().parse(xml.inputStream())

                        fun field(name: String): String = document.getElementsByTagName(name).item(0).textContent
                        assertEquals("Wire round trip", field("Series"))
                        assertEquals(number, field("Title"))
                        assertEquals(number, field("Number"))
                        assertEquals("pt-BR", field("LanguageISO"))
                        assertEquals(result.fileCount.toString(), field("PageCount"))
                        assertEquals(result.fileCount, document.getElementsByTagName("Page").length)
                        assertEquals(XMLConstants.W3C_XML_SCHEMA_NS_URI, document.documentElement.lookupNamespaceURI("ty"))
                        assertEquals(0, document.getElementsByTagName("Web").length)

                        val opened = app.call("/reader/chapters?sourceId=$source&mangaId=$manga&chapterId=$chapter", admin)
                        assertEquals(200, opened.statusCode())
                        val reading = opened.tree()
                        assertEquals("downloaded", reading.path("origin").asString())
                        assertEquals(result.fileCount, reading.path("images").size())
                        val readingId = reading.path("readingId").asString()
                        val image = app.call("/reader/readings/$readingId/images/0", admin)
                        assertEquals(200, image.statusCode())
                        number to image.body()
                    }.toMap()
            val chapters = app.call("/reading/v1/manga/$libraryId/chapters", admin, headers = headers)
            assertEquals(200, chapters.statusCode())
            val items = chapters.tree().path("items")
            assertEquals(2, items.size())
            for (item in items) {
                val pages = app.call("/reading/v1/${item.path("pagesUrl").asString()}", admin, headers = headers)
                assertEquals(200, pages.statusCode())
                assertEquals(item.path("pageCount").asInt(), pages.tree().path("pages").size())
                val firstPage = pages.tree().path("pages").path(0)
                val image = app.call("/reading/v1/${firstPage.path("url").asString()}", admin, headers = headers)
                assertEquals(200, image.statusCode())
                assertArrayEquals(results.getValue(item.path("number").asString()), image.body())
            }
        }
    }

    /** A counter the `test.kotlin` source writes to its statistics file, 0 before it is written. */
    private fun counter(
        stats: Path,
        name: String,
    ): Int = runCatching { json.readTree(Files.readString(stats)).path(name).asInt() }.getOrDefault(0)

    /** A raw HTTP/1.1 request for [path] under `/api`, as a browser sends it. */
    private fun request(
        path: String,
        cookie: String,
    ) = "GET /api$path HTTP/1.1\r\nHost: 127.0.0.1\r\nCookie: $cookie\r\n\r\n"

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

    @Test
    fun `an online image the reader abandons before it is ready is cancelled in the runner`() {
        val control = Files.writeString(directory.resolve("control.json"), """{"holdImages":true}""")
        val stats = directory.resolve("stats.json")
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
                val base = "http://127.0.0.1:${app.port}/api"
                val admin = TestSessions.signIn(base, "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
                listOf("leitor", "outro").forEach { name ->
                    val created = app.call("/users", admin, "POST", """{"username":"$name","password":"$name-password","role":"reader"}""")
                    assertEquals(200, created.statusCode())
                }
                val reader = TestSessions.signIn(base, "/auth/login", "leitor", "leitor-password")
                val other = TestSessions.signIn(base, "/auth/login", "outro", "outro-password")
                // The source counts in each worker: one worker keeps every count in the statistics file.
                val settings = String(app.call("/settings/runner", admin).body()).replace(Regex(""""workers":\d+"""), """"workers":1""")
                assertEquals(200, app.call("/settings/runner", admin, "PUT", settings).statusCode())
                val searched = app.call("/catalog/test.kotlin/search", admin, "POST", """{"query":"Wire"}""")
                assertEquals(200, searched.statusCode(), String(searched.body()))
                assertEquals(200, app.call("/library/test.kotlin/9007199254740993", admin, "PUT").statusCode())
                val opened = app.call("/reader/chapters?sourceId=test.kotlin&mangaId=9007199254740993&chapterId=chapter-1", reader)
                assertEquals(200, opened.statusCode(), String(opened.body()))
                val readingId = opened.tree().path("readingId").asString()
                val image = { index: Int -> "/reader/readings/$readingId/images/$index" }

                // The CIO engine does not notice a client that closes its connection while the image is
                // not ready: the call is not cancelled, so the operation keeps running (design D1).
                Socket("127.0.0.1", app.port).use { socket ->
                    socket.getOutputStream().write(
                        request(image(0), reader).toByteArray(),
                    )
                    socket.getOutputStream().flush()
                    eventually("the held image must start") { counter(stats, "images") >= 1 }
                }
                Thread.sleep(2_000)
                assertEquals(0, counter(stats, "imagesCancelled"), "the engine started noticing disconnections: review design D1")

                // The reader says it gave up: the operation is cancelled, only for the reading's owner.
                val waiting =
                    http.sendAsync(
                        HttpRequest
                            .newBuilder(URI("$base${image(1)}"))
                            .header("Cookie", reader)
                            .build(),
                        HttpResponse.BodyHandlers.ofByteArray(),
                    )
                eventually("the second held image must start") { counter(stats, "images") >= 2 }
                val ignored = app.call(image(1), other, "DELETE")
                assertEquals(204, ignored.statusCode())
                assertTrue(ignored.cache().contains("no-store"))
                assertEquals(204, app.call("/reader/readings/unknown/images/1", reader, "DELETE").statusCode())
                Thread.sleep(500)
                assertEquals(0, counter(stats, "imagesCancelled"))
                assertFalse(waiting.isDone)
                assertEquals(204, app.call(image(1), reader, "DELETE").statusCode())
                eventually("the abandoned image must be cancelled") { counter(stats, "imagesCancelled") == 1 }
                assertTrue(waiting.get(20, TimeUnit.SECONDS).statusCode() >= 400)
                // The image left behind by the closed connection is cancelled the same way.
                assertEquals(204, app.call(image(0), reader, "DELETE").statusCode())
                eventually("the image of the closed connection must be cancelled") { counter(stats, "imagesCancelled") == 2 }
            }
    }

    @Test
    fun `closing the reader cancels a pending page list and a pending image in the runner`() {
        val control = Files.writeString(directory.resolve("control.json"), """{"holdPageLists":true}""")
        val stats = directory.resolve("stats.json")
        val data = directory.resolve("business")
        TestServer
            .start(directory, properties = mapOf("manga.data-directory" to data.toString(), "manga.scheduler-enabled" to "false"))
            .use { app ->
                RunnerFixture.install(app, data, control, stats)
                val admin = TestSessions.cookie(app)
                val settings = String(app.call("/settings/runner", admin).body()).replace(Regex("""workers":\d+"""), """workers":1""")
                assertEquals(200, app.call("/settings/runner", admin, "PUT", settings).statusCode())
                assertEquals(200, app.call("/catalog/test.kotlin/search", admin, "POST", """{"query":"Wire"}""").statusCode())
                assertEquals(200, app.call("/library/test.kotlin/9007199254740993", admin, "PUT").statusCode())
                val firstId = "1".repeat(32)
                val secondId = "2".repeat(32)
                val chapter = "/reader/chapters?sourceId=test.kotlin&mangaId=9007199254740993&chapterId=chapter-1"

                fun opening(visitId: String) =
                    http.sendAsync(
                        HttpRequest
                            .newBuilder(URI("${app.base}/api$chapter&visitId=$visitId"))
                            .header("Cookie", admin)
                            .build(),
                        HttpResponse.BodyHandlers.ofByteArray(),
                    )

                val first = opening(firstId)
                eventually("the page list must start") {
                    check(!first.isDone) { "The page list failed before cancellation: ${String(first.join().body())}" }
                    counter(stats, "pageLists") == 1
                }
                assertEquals(204, app.call("/reader/close?visitId=$firstId", admin, "POST").statusCode())
                eventually("closing the first tab must cancel its page list") { counter(stats, "pageListsCancelled") == 1 }
                assertEquals(410, first.get(20, TimeUnit.SECONDS).statusCode())
                assertEquals(410, app.call("$chapter&visitId=$firstId", admin).statusCode())
                assertEquals(1, counter(stats, "pageLists"))

                Files.writeString(control, """{"holdImages":true}""")
                val result = opening(secondId).get(20, TimeUnit.SECONDS)
                assertEquals(200, result.statusCode(), String(result.body()))
                val readingId = result.tree().path("readingId").asString()
                val image = "/reader/readings/$readingId/images/0"
                Socket("127.0.0.1", app.port).use { socket ->
                    socket.getOutputStream().write(request(image, admin).toByteArray())
                    socket.getOutputStream().flush()
                    eventually("the image must start") { counter(stats, "images") == 1 }
                }
                assertEquals(204, app.call("/reader/close?visitId=$secondId", admin, "POST").statusCode())
                eventually("closing the second tab must cancel its image") { counter(stats, "imagesCancelled") == 1 }
                assertEquals(410, app.call(image, admin).statusCode())
            }
    }

    @Test
    fun `a reader reads online and downloaded chapters without job ids or curator actions`() {
        // The source lists a comments link for its chapter.
        val control = Files.writeString(directory.resolve("control.json"), """{"commentsUrls":true}""")
        run {
            val downloads = directory.resolve("downloads")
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
                    RunnerFixture.install(app, directory.resolve("business"), control)
                    val base = "http://127.0.0.1:${app.port}/api"
                    // A fresh volume: complete the setup here instead of reusing a cookie cached for this port.
                    val admin = TestSessions.signIn(base, "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
                    listOf("leitor", "outro").forEach { name ->
                        val created =
                            app.call("/users", admin, "POST", """{"username":"$name","password":"$name-password","role":"reader"}""")
                        assertEquals(200, created.statusCode())
                    }
                    val reader = TestSessions.signIn(base, "/auth/login", "leitor", "leitor-password")
                    val other = TestSessions.signIn(base, "/auth/login", "outro", "outro-password")

                    val curatorBody = """{"username":"curador","password":"curator-password","role":"curator"}"""
                    assertEquals(200, app.call("/users", admin, "POST", curatorBody).statusCode())
                    val curator = TestSessions.signIn(base, "/auth/login", "curador", "curator-password")

                    // Source metadata remains available on library works.
                    assertEquals(
                        "test.kotlin",
                        app
                            .call("/sources", reader)
                            .tree()
                            .path(0)
                            .path("id")
                            .asString(),
                    )
                    assertEquals(200, app.call("/sources/test.kotlin/filters", curator).statusCode())
                    assertEquals(200, app.call("/catalog/test.kotlin/search", curator, "POST", """{"query":"Wire"}""").statusCode())
                    val details = app.call("/catalog/test.kotlin/9007199254740993/details", curator, "POST")
                    assertEquals(200, details.statusCode())
                    assertEquals(
                        "chapter-1",
                        details
                            .tree()
                            .path("chapters")
                            .path(0)
                            .path("id")
                            .asString(),
                    )

                    // ...and nothing that changes the library or the queue, nor the curator screens.
                    for ((method, path) in listOf(
                        "POST" to "/downloads",
                        "GET" to "/downloads",
                        "GET" to "/sources/test.kotlin/filters",
                        "POST" to "/catalog/test.kotlin/search",
                        "POST" to "/catalog/searches/missing/cancel",
                        "POST" to "/catalog/test.kotlin/9007199254740993/details",
                        "GET" to "/catalog/test.kotlin/9007199254740993/cover",
                        "PUT" to "/library/test.kotlin/9007199254740993",
                        "POST" to "/interventions/unknown/access",
                        "GET" to "/source-installations",
                        "GET" to "/sources/test.kotlin/preferences",
                        "GET" to "/runtime",
                    )) {
                        val refused = app.call(path, reader, method, if (method == "GET") null else "{}")
                        assertEquals(403, refused.statusCode(), "$method $path")
                    }

                    // Online: page list, images streamed as bytes and never cached.
                    val chapter = "/reader/chapters?sourceId=test.kotlin&mangaId=9007199254740993&chapterId=chapter-1"
                    assertEquals(404, app.call(chapter, reader).statusCode())
                    val progress = "/me/reading-progress?sourceId=test.kotlin&mangaId=9007199254740993"
                    assertEquals(
                        "unavailable",
                        app
                            .call(progress, reader)
                            .tree()
                            .path("next")
                            .path("kind")
                            .asString(),
                    )
                    assertEquals(
                        "start",
                        app
                            .call(progress, curator)
                            .tree()
                            .path("next")
                            .path("kind")
                            .asString(),
                    )
                    assertEquals(200, app.call(chapter, curator).statusCode())
                    assertEquals(200, app.call("/library/test.kotlin/9007199254740993", curator, "PUT").statusCode())
                    assertEquals(200, app.call("/library/test.kotlin/9007199254740993", reader).statusCode())
                    val online = app.call(chapter, reader)
                    assertEquals(200, online.statusCode(), String(online.body()))
                    assertTrue(online.cache().contains("no-store"))
                    val onlineBody = online.tree()
                    assertEquals("online", onlineBody.path("origin").asString())
                    assertEquals("1", onlineBody.path("chapter").path("number").asString())
                    assertEquals("Wire round trip", onlineBody.path("work").path("title").asString())
                    assertEquals("https://fixture.invalid/comments/chapter-1", onlineBody.path("commentsUrl").asString())
                    // The online limit comes from the runner settings when the chapter opens.
                    assertEquals(4, onlineBody.path("onlineConcurrency").asInt())
                    val runner = String(app.call("/settings/runner", admin).body())
                    val limited = runner.replace(""""onlineImagesPerReading":4""", """"onlineImagesPerReading":2""")
                    assertEquals(200, app.call("/settings/runner", admin, "PUT", limited).statusCode())
                    assertEquals(
                        2,
                        app
                            .call(chapter, reader)
                            .tree()
                            .path("onlineConcurrency")
                            .asInt(),
                    )
                    assertEquals(
                        listOf(0, 1),
                        onlineBody.path("images").let { images ->
                            (0 until images.size()).map { images.path(it).path("sourcePage").asInt() }
                        },
                    )
                    val readingId = onlineBody.path("readingId").asString()
                    val image = app.call("/reader/readings/$readingId/images/1", reader, headers = mapOf("Accept-Encoding" to "gzip, br"))
                    assertEquals(200, image.statusCode())
                    assertEquals("image/png", image.headers().firstValue("Content-Type").orElse(""))
                    assertTrue(image.headers().firstValue("Content-Encoding").isEmpty)
                    assertTrue(image.cache().contains("no-store"))
                    assertArrayEquals(ByteArray(64) { 37 }, image.body())
                    assertEquals(410, app.call("/reader/readings/$readingId/images/1", other).statusCode())
                    assertEquals(
                        "READING_EXPIRED",
                        app
                            .call("/reader/readings/$readingId/images/0", other)
                            .tree()
                            .path("code")
                            .asString(),
                    )
                    assertEquals(404, app.call("/reader/readings/$readingId/images/2", reader).statusCode())
                    assertEquals(404, app.call("/reader/verifications/unknown", reader).statusCode())
                    // Reading online created no job.
                    assertEquals(
                        0,
                        app
                            .call("/downloads", admin)
                            .tree()
                            .path("jobs")
                            .size(),
                    )

                    // Downloaded: the curator's completed output is preferred, immutable and validated by its hash.
                    val submitted =
                        app.call(
                            "/downloads",
                            admin,
                            "POST",
                            """{"sourceId":"test.kotlin","mangaId":"9007199254740993","chapterIds":["chapter-1"]}""",
                        )
                    val jobId =
                        submitted
                            .tree()
                            .path(0)
                            .path("id")
                            .asString()
                    val png = TestImages.png(8, 12)
                    val checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(png))
                    val library = Files.createDirectories(downloads).toRealPath(NOFOLLOW_LINKS).resolve("library")
                    val folder = Files.createDirectories(library.resolve("manga-Wire-0123abcd/chapter-1-$jobId"))
                    Files.write(folder.resolve("000000__000000.png"), png)
                    Files.writeString(
                        folder.resolve("manifest.json"),
                        """{"version":1,"downloadId":"$jobId","sourcePageCount":1,"outputFileCount":1,""" +
                            """"options":{"saveAsCbz":false,"splitTallImages":true,"splitTargetHeightPx":4096},""" +
                            """"files":[{"page":0,"part":0,"name":"000000__000000.png","bytes":${png.size},"checksum":"$checksum"}]}""",
                    )
                    val queue = app.get(QueueStore::class.java)
                    val job = checkNotNull(queue.job(jobId))
                    assertTrue(
                        queue.updateJob(
                            job.copy(
                                status = JobStatus.COMPLETED,
                                outputFileCount = 1,
                                options = job.options.copy(saveAsCbz = false),
                            ),
                        ),
                    )
                    app.registerDownload(checkNotNull(queue.job(jobId)), library.parent, folder)
                    val downloaded = app.call(chapter, reader)
                    assertEquals(200, downloaded.statusCode())
                    assertFalse(String(downloaded.body()).contains(jobId), "the reader must never see job ids")
                    val downloadedBody = downloaded.tree()
                    assertEquals("downloaded", downloadedBody.path("origin").asString())
                    assertTrue(downloadedBody.path("onlineConcurrency").let { it.isNull || it.isMissingNode })
                    assertEquals("https://fixture.invalid/comments/chapter-1", downloadedBody.path("commentsUrl").asString())
                    assertEquals(
                        8,
                        downloadedBody
                            .path("images")
                            .path(0)
                            .path("width")
                            .asInt(),
                    )
                    assertEquals(
                        12,
                        downloadedBody
                            .path("images")
                            .path(0)
                            .path("height")
                            .asInt(),
                    )
                    val stored = app.call("/reader/readings/${downloadedBody.path("readingId").asString()}/images/0", reader)
                    assertEquals(200, stored.statusCode())
                    assertArrayEquals(png, stored.body())
                    assertEquals("\"$checksum\"", stored.headers().firstValue("ETag").orElse(""))
                    assertTrue(stored.cache().contains("immutable") && stored.cache().contains("private"))
                    val revalidated =
                        app.call(
                            "/reader/readings/${downloadedBody.path("readingId").asString()}/images/0",
                            reader,
                            headers = mapOf("If-None-Match" to "\"$checksum\""),
                        )
                    assertEquals(304, revalidated.statusCode())
                    assertFalse(String(app.call(chapter, other).body()).contains(jobId))
                    assertEquals(204, app.call("/library/test.kotlin/9007199254740993", curator, "DELETE").statusCode())
                    assertEquals(404, app.call(chapter, reader).statusCode())
                    assertEquals(404, app.call("/reader/readings/$readingId/images/1", reader).statusCode())
                }
        }
    }
}
