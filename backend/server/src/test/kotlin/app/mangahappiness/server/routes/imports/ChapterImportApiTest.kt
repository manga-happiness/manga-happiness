package app.mangahappiness.server.routes.imports

import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisor
import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisorState
import app.mangahappiness.server.http.session
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import app.mangahappiness.server.testing.registerDownload
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The chapter import over HTTP: curators and administrators only, streamed uploads with typed
 * limits, and an imported chapter read like any download by the reader and the reading API.
 */
@Timeout(180)
class ChapterImportApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson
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

    private fun TestServer.base() = "http://127.0.0.1:$port"

    private fun TestServer.call(
        path: String,
        cookie: String? = null,
        method: String = "GET",
        body: String? = null,
        key: String? = null,
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI(if (path.startsWith("http")) path else base() + path)).timeout(Duration.ofSeconds(60))
        if (body != null) builder.header("Content-Type", "application/json")
        if (cookie != null) builder.header("Cookie", cookie)
        if (key != null) builder.header("X-API-Key", key)
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun TestServer.upload(
        session: String,
        path: String,
        bytes: ByteArray,
        cookie: String,
        chunked: Boolean = false,
    ): HttpResponse<ByteArray> {
        val publisher =
            if (chunked) HttpRequest.BodyPublishers.ofInputStream { bytes.inputStream() } else HttpRequest.BodyPublishers.ofByteArray(bytes)
        val request =
            HttpRequest
                .newBuilder(URI("${base()}/api/imports/chapters/$session/files"))
                .timeout(Duration.ofSeconds(60))
                .header("Cookie", cookie)
                .header("Content-Type", "application/octet-stream")
                .header("X-Import-Path", URLEncoder.encode(path, StandardCharsets.UTF_8).replace("+", "%20"))
                .PUT(publisher)
                .build()
        return http.send(request, HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun HttpResponse<ByteArray>.tree(): JsonNode = json.readTree(body())

    private fun JsonNode.items(): List<JsonNode> = (0 until size()).map(::path)

    private fun TestServer.user(
        admin: String,
        name: String,
        role: String,
    ): String {
        val created = call("/api/users", admin, "POST", """{"username":"$name","password":"$name-password","role":"$role"}""")
        assertEquals(200, created.statusCode(), String(created.body()))
        return TestSessions.signIn("${base()}/api", "/auth/login", name, "$name-password")
    }

    /** Waits until the session leaves an asynchronous step. */
    private fun TestServer.settled(
        session: String,
        cookie: String,
    ): JsonNode {
        val deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos()
        while (true) {
            val view = call("/api/imports/chapters/$session", cookie).tree()
            if (view.path("state").asString() !in setOf("ANALYZING", "QUEUED", "APPLYING")) return view
            check(System.nanoTime() < deadline) { "Session $session did not settle" }
            Thread.sleep(50)
        }
    }

    private fun sha256(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** A CBZ written by another installation: images and a manifest naming the chapter. */
    private fun exported(
        chapterId: String,
        images: List<ByteArray>,
    ): ByteArray {
        val names = images.indices.map { "%06d__000001.png".format(it + 1) }
        val manifest =
            TestJson
                .write(
                    buildJsonObject {
                        put("version", 1)
                        put("downloadId", "elsewhere")
                        put(
                            "chapter",
                            buildJsonObject {
                                put("sourceId", ReadingLibraryFixture.SOURCE)
                                put("mangaId", "manga")
                                put("chapterId", chapterId)
                                put("number", "1")
                            },
                        )
                        put("sourcePageCount", images.size)
                        put("outputFileCount", images.size)
                        put(
                            "options",
                            buildJsonObject {
                                put("saveAsCbz", true)
                                put("splitTallImages", false)
                                put("splitTargetHeightPx", 4096)
                            },
                        )
                        put(
                            "files",
                            JsonArray(
                                images.mapIndexed { index, bytes ->
                                    buildJsonObject {
                                        put("page", index)
                                        put("part", 0)
                                        put("name", names[index])
                                        put("bytes", bytes.size)
                                        put("checksum", sha256(bytes))
                                    }
                                },
                            ),
                        )
                    },
                ).encodeToByteArray()
        return ByteArrayOutputStream().use { bytes ->
            ZipOutputStream(bytes).use { zip ->
                (names.zip(images) + ("manifest.json" to manifest)).forEach { (name, content) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(content)
                    zip.closeEntry()
                }
            }
            bytes.toByteArray()
        }
    }

    /** A download completed by the real processor before manifests recorded the chapter identity. */
    private fun TestServer.existingDownload(chapterId: String): app.mangahappiness.domain.models.download.DownloadedChapter {
        val queue = get(app.mangahappiness.application.stores.QueueStore::class.java)
        val files = get(app.mangahappiness.infrastructure.storage.LocalDownloadFiles::class.java)
        val processor = get(app.mangahappiness.infrastructure.storage.LocalChapterProcessor::class.java)
        val reference =
            app.mangahappiness.domain.models.source
                .SourceReference(ReadingLibraryFixture.SOURCE, chapterId, "{}")
        val job =
            queue.submit(
                app.mangahappiness.domain.models.download.DownloadJob(
                    "existing-$chapterId",
                    ReadingLibraryFixture.SOURCE,
                    "manga",
                    chapterId,
                    "Work",
                    "Chapter 2",
                    reference,
                    app.mangahappiness.domain.models.download
                        .OutputOptions(true, false, 4096),
                    createdAt = 1,
                    updatedAt = 1,
                    sourceRevision = ReadingLibraryFixture.REVISION,
                    chapterNumber = "2",
                ),
            )
        val pages =
            (0..1).map { index ->
                val page =
                    app.mangahappiness.domain.models.download.DownloadPage(
                        job.id,
                        "p$index",
                        index,
                        app.mangahappiness.domain.models.source
                            .SourceReference(ReadingLibraryFixture.SOURCE, "p$index", "{}"),
                        operationId = "existing-op-$index",
                    )
                val bytes = ReadingLibraryFixture.png(20, 20, 90 + index)
                val stored =
                    files.receive(
                        page,
                        app.mangahappiness.application.models
                            .SourceImage("image/png", bytes.size.toLong(), bytes.inputStream()),
                    ) { false }
                page.copy(
                    status = app.mangahappiness.domain.models.download.PageStatus.COMPLETE,
                    fileName = stored.fileName,
                    bytes = stored.bytes,
                    contentType = stored.contentType,
                    checksum = stored.checksum,
                )
            }
        queue.replacePages(job.id, pages)
        val output = processor.process(job, queue.pages(job.id)) { false }
        val archive = downloads.toRealPath().resolve(output.path)
        check(
            queue.updateJob(
                job.copy(
                    status = app.mangahappiness.domain.models.download.JobStatus.COMPLETED,
                    sourcePageCount = 2,
                    outputFileCount = 2,
                ),
            ),
        )
        return registerDownload(checkNotNull(queue.job(job.id)), downloads.toRealPath(), archive)
    }

    private fun outputFile(download: app.mangahappiness.domain.models.download.DownloadedChapter): String =
        downloads.toRealPath().resolve(download.relativePath).toString()

    private fun manifestOf(output: String): JsonNode =
        java.util.zip
            .ZipFile(output)
            .use { zip -> json.readTree(zip.getInputStream(zip.getEntry("manifest.json")).readAllBytes()) }

    @Test
    fun `an installation imports a Mihon folder with and without replacement and reads it all locally`() {
        run {
            val existing =
                start().use { app ->
                    val seed = ReadingLibraryFixture(app, downloads)
                    seed.install()
                    seed.library.add(seed.snapshot("Work", "manga", listOf("ch2" to "2", "ch1" to "1")))
                    app.existingDownload("ch2")
                }

            start().use { app ->
                assertEquals("ch2", manifestOf(outputFile(existing)).path("chapter").path("chapterId").asString())
                val seed = ReadingLibraryFixture(app, downloads)
                val work = checkNotNull(seed.library.library().single())
                val admin = TestSessions.cookie(app)
                val curator = app.user(admin, "curadora", "curator")
                val chapter = "/api/reader/chapters?sourceId=${ReadingLibraryFixture.SOURCE}&mangaId=manga&chapterId=ch2"
                assertEquals(
                    "downloaded",
                    app
                        .call(chapter, curator)
                        .tree()
                        .path("origin")
                        .asString(),
                )

                val pages = listOf(ReadingLibraryFixture.png(25, 30, 7), ReadingLibraryFixture.png(25, 31, 8))

                fun importMihon(replace: Boolean): JsonNode {
                    val session =
                        app
                            .call("/api/imports/chapters", curator, "POST")
                            .tree()
                            .path("id")
                            .asString()
                    for ((index, bytes) in pages.withIndex()) {
                        val uploaded = app.upload(session, "Fonte Teste (PT-BR)/Work/Grupo_Chapter 2/00${index + 1}.png", bytes, curator)
                        assertEquals(200, uploaded.statusCode(), String(uploaded.body()))
                    }
                    app.call("/api/imports/chapters/$session/analyze", curator, "POST")
                    val review = app.settled(session, curator)
                    val item = review.path("items").items().single()
                    assertEquals("MIHON", item.path("suggestionLayer").asString())
                    assertEquals(work.libraryId, item.path("suggestedLibraryId").asString())
                    assertTrue(item.path("assignment").isNull, "a suggestion is not an assignment")
                    val accepted =
                        app
                            .call(
                                "/api/imports/chapters/$session/items/accept-suggestions",
                                curator,
                                "POST",
                                """{"itemIds":["${item.path("id").asString()}"]}""",
                            ).tree()
                    val chosen = accepted.path("items").path(0)
                    assertEquals("ch2", chosen.path("assignment").path("chapterId").asString())
                    assertTrue(chosen.path("chapter").path("downloaded").asBoolean())
                    app.call("/api/imports/chapters/$session/confirm", curator, "POST", """{"replaceExisting":$replace}""")
                    return app
                        .settled(session, curator)
                        .path("items")
                        .path(0)
                        .path("result")
                }

                val skipped = importMihon(replace = false)
                assertEquals("SKIPPED", skipped.path("outcome").asString())
                assertEquals("ALREADY_DOWNLOADED", skipped.path("reason").asString())
                assertTrue(seed.downloaded.downloaded(existing.id) != null)

                val replaced = importMihon(replace = true)
                assertEquals("IMPORTED", replaced.path("outcome").asString())
                assertEquals("REPLACED", replaced.path("reason").asString())
                assertTrue(seed.downloaded.downloaded(existing.id) == null)
                // The job that downloaded it stays in the history; its files go with the next removal pass.
                assertTrue(seed.queue.job(existing.id) != null)
                app.components.downloads.outputRemovals
                    .run()
                assertTrue(Files.notExists(downloads.toRealPath().resolve(existing.relativePath)))

                // The reader and the reading API now serve the imported output, page for page.
                val opened = app.call(chapter, curator).tree()
                assertEquals("downloaded", opened.path("origin").asString())
                assertArrayEquals(
                    pages[0],
                    app.call("/api/reader/readings/${opened.path("readingId").asString()}/images/0", curator).body(),
                )
                val key =
                    app
                        .call("/api/me/reading-api-keys", curator, "POST", """{"name":"Phone"}""")
                        .tree()
                        .path("secret")
                        .asString()
                assertEquals(
                    204,
                    app.call("/api/me/library/entries", curator, "POST", """{"libraryIds":["${work.libraryId}"]}""").statusCode(),
                )
                val apiBase = URI("${app.base()}/api/reading/v1/")
                val listed = app.call(apiBase.resolve("manga/${work.libraryId}/chapters").toString(), key = key).tree().path("items")
                val imported = listed.items().single { it.path("number").asString() == "2" }
                val served = app.call(apiBase.resolve(imported.path("pagesUrl").asString()).toString(), key = key).tree().path("pages")
                assertArrayEquals(pages[1], app.call(apiBase.resolve(served.path(1).path("url").asString()).toString(), key = key).body())
                // No uploaded file remains to be served, and nothing reached a source: the runner never started.
                assertTrue(
                    Files.walk(downloads.resolve("staging/imports")).use { paths -> paths.noneMatch { Files.isRegularFile(it) } },
                )
                assertEquals(RunnerSupervisorState.STOPPED, app.get<RunnerSupervisor>().state)
                assertEquals(null, app.get<RunnerSupervisor>().current())
            }
        }
    }

    @Test
    fun `only curators import, uploads are limited and an imported chapter is read from its own output`() {
        start().use { app ->
            val seed = ReadingLibraryFixture(app, downloads)
            seed.install()
            val work = seed.library.add(seed.snapshot("Work", "manga", listOf("ch2" to "2", "ch1" to "1")))
            val admin = TestSessions.cookie(app)
            val reader = app.user(admin, "leitora", "reader")
            val curator = app.user(admin, "curadora", "curator")

            // Readers never reach the import, not even to look.
            for ((method, path) in listOf(
                "GET" to "/api/imports/chapters/queue",
                "GET" to "/api/imports/chapters/history",
                "GET" to "/api/imports/chapters/drafts",
                "POST" to "/api/imports/chapters/actions",
                "POST" to "/api/imports/chapters",
                "GET" to "/api/imports/chapters/works",
            )) {
                val refused = app.call(path, reader, method)
                assertEquals(403, refused.statusCode(), path)
                assertEquals("FORBIDDEN", refused.tree().path("code").asString())
            }
            // Only administrators change the upload limits; out of range values are refused.
            assertEquals(403, app.call("/api/settings/imports", curator).statusCode())
            assertEquals(403, app.call("/api/settings/imports", reader).statusCode())
            val defaults = app.call("/api/settings/imports", admin).tree()
            assertEquals(2147483648, defaults.path("maxFileBytes").asLong())
            assertEquals(20000, defaults.path("maxFiles").asInt())
            assertEquals(107374182400, defaults.path("maxPendingBytes").asLong())
            for (invalid in listOf(
                """{"maxFileBytes":4096,"maxSessionBytes":21474836480,"maxFiles":10}""",
                """{"maxFileBytes":2147483648,"maxSessionBytes":1048576,"maxFiles":10}""",
                """{"maxFileBytes":1048576,"maxSessionBytes":21474836480,"maxFiles":0}""",
                """{"maxFileBytes":1048576}""",
                """{"maxFileBytes":1048576,"maxSessionBytes":21474836480,"maxFiles":10,"maxPendingBytes":1048576}""",
            )) {
                val refused = app.call("/api/settings/imports", admin, "PUT", invalid)
                assertEquals(400, refused.statusCode(), invalid)
                assertEquals("INVALID_IMPORT_SETTINGS", refused.tree().path("code").asString())
            }
            val saved =
                app.call(
                    "/api/settings/imports",
                    admin,
                    "PUT",
                    """{"maxFileBytes":1048576,"maxSessionBytes":21474836480,"maxFiles":10}""",
                )
            assertEquals(200, saved.statusCode(), String(saved.body()))
            assertEquals(
                1048576,
                app
                    .call("/api/imports/chapters/limits", curator)
                    .tree()
                    .path("maxFileBytes")
                    .asLong(),
            )
            assertEquals(
                0,
                app
                    .call("/api/imports/chapters/queue", curator)
                    .tree()
                    .size(),
            )
            val created = app.call("/api/imports/chapters", curator, "POST")
            assertEquals(201, created.statusCode(), String(created.body()))
            assertTrue(
                created
                    .headers()
                    .firstValue("Cache-Control")
                    .orElse("")
                    .contains("no-store"),
            )
            val session = created.tree().path("id").asString()
            assertEquals(
                1048576,
                created
                    .tree()
                    .path("limits")
                    .path("maxFileBytes")
                    .asLong(),
            )
            assertEquals(403, app.upload(session, "x.cbz", byteArrayOf(1), reader).statusCode())
            // Another curator does not see this session.
            val other = app.user(admin, "outra", "curator")
            assertEquals(404, app.call("/api/imports/chapters/$session", other).statusCode())

            // Limits answer with a typed error and the published limit, declared or streamed.
            for (chunked in listOf(false, true)) {
                val tooLarge = app.upload(session, "big.cbz", ByteArray(1048577), curator, chunked)
                assertEquals(413, tooLarge.statusCode())
                assertEquals("IMPORT_FILE_TOO_LARGE", tooLarge.tree().path("code").asString())
                assertEquals(1048576, tooLarge.tree().path("limit").asLong())
            }
            assertEquals(
                "IMPORT_INVALID_PATH",
                app
                    .upload(session, "../x.cbz", byteArrayOf(1), curator)
                    .tree()
                    .path("code")
                    .asString(),
            )

            val images = listOf(ReadingLibraryFixture.png(30, 40, 3), ReadingLibraryFixture.png(50, 20, 4))
            val uploaded = app.upload(session, "Exportados/chapter-Chapter 1.cbz", exported("ch1", images), curator, chunked = true)
            assertEquals(200, uploaded.statusCode(), String(uploaded.body()))
            assertEquals(200, app.call("/api/imports/chapters/$session/analyze", curator, "POST").statusCode())
            val review = app.settled(session, curator)
            assertEquals("REVIEW", review.path("state").asString())
            val item = review.path("items").items().single()
            assertEquals("MANIFEST", item.path("assignment").path("origin").asString())
            assertEquals("ch1", item.path("assignment").path("chapterId").asString())
            assertEquals("Work", review.path("works").path(work.libraryId).asString())
            assertTrue(review.path("blockers").isEmpty())

            val confirmed = app.call("/api/imports/chapters/$session/confirm", curator, "POST", """{"replaceExisting":false}""")
            assertEquals(200, confirmed.statusCode(), String(confirmed.body()))
            assertEquals("QUEUED", confirmed.tree().path("state").asString())
            val report = app.settled(session, curator)
            assertEquals("DONE", report.path("state").asString())
            assertEquals("curadora", report.path("ownerName").asString())
            val result = report.path("items").path(0).path("result")
            assertEquals("IMPORTED", result.path("outcome").asString())
            // A downloaded chapter of origin IMPORTED, and no job in the queue or the history.
            val downloaded = checkNotNull(seed.downloaded.downloaded(result.path("jobId").asString()))
            assertEquals(DownloadOrigin.IMPORTED, downloaded.origin)
            assertTrue(downloaded.relativePath.startsWith("library/"))
            assertTrue(seed.queue.jobs().isEmpty())
            // The upload itself is gone and was never a servable output.
            assertTrue(
                Files.list(downloads.resolve("staging/imports")).use { list -> list.toList() }.all {
                    Files.list(it).use { files -> files.count() } ==
                        0L
                },
            )

            // The web reader opens the imported output like a download, without a source.
            val chapter = app.call("/api/reader/chapters?sourceId=${ReadingLibraryFixture.SOURCE}&mangaId=manga&chapterId=ch1", curator)
            assertEquals(200, chapter.statusCode(), String(chapter.body()))
            assertEquals("downloaded", chapter.tree().path("origin").asString())
            val reading = chapter.tree().path("readingId").asString()
            assertArrayEquals(images[1], app.call("/api/reader/readings/$reading/images/1", curator).body())

            // And the reading API lists and serves it with a personal key.
            val key =
                app
                    .call("/api/me/reading-api-keys", reader, "POST", """{"name":"Phone"}""")
                    .tree()
                    .path("secret")
                    .asString()
            assertEquals(
                204,
                app.call("/api/me/library/entries", reader, "POST", """{"libraryIds":["${work.libraryId}"]}""").statusCode(),
            )
            val apiBase = URI("${app.base()}/api/reading/v1/")
            val chapters = app.call(apiBase.resolve("manga/${work.libraryId}/chapters").toString(), key = key).tree().path("items")
            val imported = chapters.items().single { it.path("number").asString() == "1" }
            assertEquals(2, imported.path("pageCount").asInt())
            val pages = app.call(apiBase.resolve(imported.path("pagesUrl").asString()).toString(), key = key).tree().path("pages")
            assertArrayEquals(images[0], app.call(apiBase.resolve(pages.path(0).path("url").asString()).toString(), key = key).body())

            // Every curator sees the finished import in the history, and anyone of them can remove it.
            val history = app.call("/api/imports/chapters/history", other).tree()
            assertEquals(1, history.path("total").asInt())
            val listed = history.path("batches").path(0)
            assertEquals(session, listed.path("id").asString())
            assertEquals("curadora", listed.path("ownerName").asString())
            assertEquals(1, listed.path("outcomes").path("IMPORTED").asInt())
            assertEquals(listOf("Work"), listed.path("titles").items().map { it.asString() })
            assertEquals(200, app.call("/api/imports/chapters/$session", other).statusCode())
            assertEquals(400, app.call("/api/imports/chapters/history?size=7", other).statusCode())
            val paused = app.call("/api/imports/chapters/actions", other, "POST", """{"action":"pause"}""")
            assertEquals(0, paused.tree().path("changed").asInt())
            assertEquals(409, app.call("/api/imports/chapters/$session/pause", other, "POST").statusCode())
            assertEquals(204, app.call("/api/imports/chapters/$session", other, "DELETE").statusCode())
            assertEquals(404, app.call("/api/imports/chapters/$session", curator).statusCode())
            assertEquals(
                0,
                app
                    .call("/api/imports/chapters/history", curator)
                    .tree()
                    .path("total")
                    .asInt(),
            )
            assertTrue(seed.downloaded.downloaded(downloaded.id) != null)

            // The import created no job: the queue and its history do not list it.
            assertEquals(404, app.call("/api/downloads/${downloaded.id}", curator).statusCode())
            assertEquals(
                0,
                app
                    .call("/api/downloads/history", curator)
                    .tree()
                    .path("total")
                    .asInt(),
            )
        }
    }
}
