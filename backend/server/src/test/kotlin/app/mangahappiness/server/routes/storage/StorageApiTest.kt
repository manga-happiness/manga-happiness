package app.mangahappiness.server.routes.storage

import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.server.http.query
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.RunnerFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import app.mangahappiness.server.testing.registerDownload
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

@Timeout(90)
class StorageApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson
    private val http = HttpClient.newHttpClient()

    private fun call(
        app: TestServer,
        path: String,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<ByteArray> {
        val port = app.port
        val target = URI("http://127.0.0.1:$port${if (path.startsWith("/api")) "" else "/api"}$path")
        val builder = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(60)).header("Cookie", TestSessions.cookie(app))
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun HttpResponse<ByteArray>.tree(): JsonNode = json.readTree(String(body()))

    private fun HttpResponse<ByteArray>.noStore(): Boolean = headers().firstValue("Cache-Control").orElse("").contains("no-store")

    @Test
    fun `storage usage and bulk deletions keep the library and download history consistent`() {
        val control = Files.writeString(directory.resolve("control.json"), "{}")
        try {
            val downloads = Files.createDirectories(directory.resolve("downloads"))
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
                    val empty = call(app, "/storage")
                    assertEquals(200, empty.statusCode())
                    assertTrue(empty.noStore())
                    assertEquals(listOf(0L, 0L, 0L), figures(empty.tree()))

                    val searched = call(app, "/catalog/test.kotlin/search", "POST", """{"query":"Controlled"}""")
                    assertEquals(200, searched.statusCode(), searched.body().decodeToString())
                    assertEquals(200, call(app, "/catalog/test.kotlin/9007199254740993/details", "POST").statusCode())
                    val saved = call(app, "/library/test.kotlin/9007199254740993", "PUT").tree()
                    val libraryId = saved.path("manga").path("libraryId").asString()
                    assertTrue(
                        saved
                            .path("manga")
                            .path("coverUrl")
                            .asString()
                            .contains("?v="),
                    )

                    // One completed download whose folder belongs to another job, one owned output and a user file.
                    val library = downloads.toRealPath(NOFOLLOW_LINKS).resolve("library")
                    val foreign = complete(app, library, manifestJobId = "someone-else")
                    val owned = complete(app, library)
                    val userFile = Files.writeString(Files.createDirectories(library).resolve("notes.txt"), "keep me")
                    val queued = submit(app)

                    val usage = call(app, "/storage").tree()
                    val (covers, chapters, total) = figures(usage)
                    assertTrue(covers > 0)
                    assertTrue(chapters > 0)
                    assertEquals(covers + chapters, total)

                    // Covers: freed, the library entry stays, and the cover is captured again when shown.
                    val deletedCovers = call(app, "/storage/covers/delete", "POST")
                    assertEquals(200, deletedCovers.statusCode())
                    assertTrue(deletedCovers.noStore())
                    assertEquals(covers, deletedCovers.tree().path("freedBytes").asLong())
                    assertEquals(0L, figures(call(app, "/storage").tree())[0])
                    val withoutCopy = call(app, "/library").tree().path(0)
                    assertEquals(libraryId, withoutCopy.path("libraryId").asString())
                    assertEquals("/api/library/entries/$libraryId/cover", withoutCopy.path("coverUrl").asString())
                    assertEquals(200, call(app, withoutCopy.path("coverUrl").asString()).statusCode())
                    assertTrue(
                        call(app, "/library")
                            .tree()
                            .path(0)
                            .path("coverUrl")
                            .asString()
                            .contains("?v="),
                    )
                    assertEquals(covers, figures(call(app, "/storage").tree())[0])

                    // Chapters: a foreign output is kept and reported; the owned one is removed with its record.
                    val partial = call(app, "/storage/chapters/delete", "POST")
                    assertEquals(409, partial.statusCode())
                    assertTrue(partial.noStore())
                    assertEquals("STORAGE_PARTIAL_CLEANUP", partial.tree().path("code").asString())
                    assertEquals(1, partial.tree().path("removed").asInt())
                    assertEquals(1, partial.tree().path("failed").asInt())
                    assertTrue(partial.tree().path("freedBytes").asLong() > 0)
                    val history = call(app, "/downloads/history").tree().path("jobs").associateBy { it.path("id").asString() }
                    assertEquals(3, history.size)
                    history.getValue(owned.first).let {
                        assertEquals("COMPLETED", it.path("status").asString())
                        assertTrue(it.path("outputRemoved").asBoolean())
                        assertTrue(it.path("outputPath").isNull)
                        assertEquals(0, it.path("outputFileCount").asInt())
                        assertFalse(it.path("mangaTitle").asString().isBlank())
                    }
                    assertFalse(history.getValue(foreign.first).path("outputRemoved").asBoolean())
                    assertEquals("QUEUED", history.getValue(queued).path("status").asString())
                    assertFalse(Files.exists(owned.second))
                    assertTrue(Files.exists(foreign.second.resolve("manifest.json")))
                    assertEquals("keep me", Files.readString(userFile))

                    // Once the conflict is resolved a repeated deletion removes what was left.
                    Files.writeString(foreign.second.resolve("manifest.json"), """{"downloadId":"${foreign.first}"}""")
                    val repeated = call(app, "/storage/chapters/delete", "POST")
                    assertEquals(200, repeated.statusCode())
                    assertEquals(1, repeated.tree().path("removed").asInt())
                    assertEquals(0, repeated.tree().path("failed").asInt())
                    assertTrue(call(app, "/downloads/${foreign.first}").tree().path("outputRemoved").asBoolean())
                    assertEquals(Files.size(userFile), figures(call(app, "/storage").tree())[1])
                    assertEquals("keep me", Files.readString(userFile))
                }
        } finally {
            http.close()
        }
    }

    private fun figures(usage: JsonNode): List<Long> =
        listOf(usage.path("coversBytes").asLong(), usage.path("chaptersBytes").asLong(), usage.path("totalBytes").asLong())

    private fun submit(app: TestServer): String {
        val selection = """{"sourceId":"test.kotlin","mangaId":"9007199254740993","chapterIds":["chapter-1"]}"""
        return call(app, "/downloads", "POST", selection)
            .tree()
            .path(0)
            .path("id")
            .asString()
    }

    /** Admits a download and completes it with a folder output shaped like the processor's. */
    private fun complete(
        app: TestServer,
        library: Path,
        manifestJobId: String? = null,
    ): Pair<String, Path> {
        val id = submit(app)
        val queue = app.get(QueueStore::class.java)
        val job = checkNotNull(queue.job(id))
        val folder = Files.createDirectories(library.resolve("manga-Controlled-0123abcd/chapter-Chapter-$id"))
        Files.write(folder.resolve("000000__000000.png"), ByteArray(64))
        Files.writeString(folder.resolve("manifest.json"), """{"version":1,"downloadId":"${manifestJobId ?: id}"}""")
        assertTrue(
            queue.updateJob(
                job.copy(
                    status = JobStatus.COMPLETED,
                    outputFileCount = 1,
                    options = job.options.copy(saveAsCbz = false),
                ),
            ),
        )
        // Each download stands for another chapter here, so both stay registered side by side.
        app.registerDownload(
            checkNotNull(queue.job(id)).copy(chapterId = "chapter-$id", chapterKey = null, chapterNumber = null),
            library.parent,
            folder,
        )
        return id to folder
    }
}
