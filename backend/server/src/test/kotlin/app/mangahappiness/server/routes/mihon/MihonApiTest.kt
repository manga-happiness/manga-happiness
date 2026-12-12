package app.mangahappiness.server.routes.mihon

import app.mangahappiness.application.models.MihonBackup
import app.mangahappiness.application.models.MihonCategory
import app.mangahappiness.application.models.MihonChapter
import app.mangahappiness.application.models.MihonHistory
import app.mangahappiness.application.models.MihonSource
import app.mangahappiness.application.models.MihonTracking
import app.mangahappiness.application.models.MihonWork
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.ReadingHistoryStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.infrastructure.mihon.TachibkCodec
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.RunnerFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/** Mihon import and export end to end: real runner fixture (offline identity), real SQLite and the public API. */
@Timeout(180)
class MihonApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson
    private val http = HttpClient.newHttpClient()
    private val codec = TachibkCodec()

    private fun call(
        app: TestServer,
        path: String,
        method: String = "GET",
        body: String? = null,
        cookie: String = TestSessions.cookie(app),
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(URI("${app.base}/api$path"))
                .timeout(Duration.ofSeconds(60))
                .header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun upload(
        app: TestServer,
        path: String,
        bytes: ByteArray,
        cookie: String,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("${app.base}/api$path"))
                .header("Cookie", cookie)
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun HttpResponse<String>.tree(): JsonNode = json.readTree(body())

    private fun waitFor(
        app: TestServer,
        path: String,
        state: String,
        cookie: String,
    ): JsonNode {
        val deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos()
        while (true) {
            val session = call(app, path, cookie = cookie).tree()
            if (session.path("state").asString() == state) return session
            check(System.nanoTime() < deadline) { "Mihon session did not reach $state" }
            Thread.sleep(50)
        }
    }

    private fun backup(vararg works: MihonWork): ByteArray =
        ByteArrayOutputStream()
            .also {
                codec.write(
                    MihonBackup(works.toList(), listOf(MihonCategory("Lendo", 0)), listOf(MihonSource(UPSTREAM, "Fixture"))),
                    it,
                )
            }.toByteArray()

    private fun JsonNode.work(key: Int): JsonNode = path("works").first { it.path("key").asInt() == key }

    @Test
    fun `personal and server imports merge by account and the export restores the same identities`() {
        val control = Files.writeString(directory.resolve("control.json"), """{"chapterCount":3}""")
        run {
            TestServer.start(directory).use { app ->
                RunnerFixture.install(app, directory.resolve("business"), control) { it.copy(upstreamSourceId = UPSTREAM.toString()) }

                // A server catalog work with chapters 3, 2 and 1.
                assertEquals(200, call(app, "/catalog/test.kotlin/search", "POST", """{"query":"Controlled"}""").statusCode())
                assertEquals(200, call(app, "/catalog/test.kotlin/9007199254740993/details", "POST").statusCode())
                val libraryId =
                    call(app, "/library/test.kotlin/9007199254740993", "PUT")
                        .tree()
                        .path("manga")
                        .path("libraryId")
                        .asString()

                val admin = TestSessions.cookie(app)
                val created = call(app, "/users", "POST", """{"username":"reader","password":"reader-password","role":"reader"}""")
                assertEquals(200, created.statusCode(), created.body())
                val readerId = created.tree().path("id").asString()
                val readerCookie = TestSessions.signIn("${app.base}/api", "/auth/login", "reader", "reader-password")
                // The reader already has a personal category that differs only by case.
                assertEquals(200, call(app, "/me/categories", "POST", """{"name":"lendo"}""", readerCookie).statusCode())

                val file =
                    backup(
                        MihonWork(
                            source = UPSTREAM,
                            url = "/manga/9007199254740993",
                            title = "Backup title",
                            chapters =
                                listOf(
                                    MihonChapter("/chapter/chapter-1", "Capítulo 1", read = true, chapterNumber = 1f),
                                    MihonChapter("/chapter/chapter-2", "Capítulo 2", lastPageRead = 12, chapterNumber = 2f),
                                    MihonChapter("/other/3", "Capítulo 3", read = true, chapterNumber = 3f),
                                    MihonChapter("/other/9", "Capítulo 9", read = true, chapterNumber = 9f),
                                ),
                            categories = listOf(0),
                            tracking = listOf(MihonTracking(2, 30013, trackingUrl = "https://anilist.co/manga/30013", title = "Remote")),
                        ),
                        MihonWork(source = UPSTREAM, url = "/manga/unknown", title = "Not in the catalog"),
                        MihonWork(source = 777, url = "/x/1", title = "Unknown source"),
                    )

                // A reader cannot reach the server import.
                assertEquals(403, call(app, "/mihon/server/current", cookie = readerCookie).statusCode())
                assertEquals(403, upload(app, "/mihon/server", file, readerCookie).statusCode())
                // An invalid file and a legacy JSON backup are refused with typed errors.
                assertEquals(
                    "MIHON_LEGACY_JSON",
                    upload(app, "/mihon/personal", """{"version":2}""".toByteArray(), readerCookie).tree().path("code").asString(),
                )
                assertEquals(400, upload(app, "/mihon/personal", "not a backup".toByteArray(), readerCookie).statusCode())

                // Personal import: analysis, review and confirmation.
                val started = upload(app, "/mihon/personal", file, readerCookie)
                assertEquals(201, started.statusCode(), started.body())
                val sessionId = started.tree().path("id").asString()
                var review = waitFor(app, "/mihon/personal/$sessionId", "REVIEW", readerCookie)
                assertEquals("MATCHED", review.work(0).path("state").asString())
                assertEquals(
                    libraryId,
                    review
                        .work(0)
                        .path("target")
                        .path("libraryId")
                        .asString(),
                )
                assertEquals("NOT_IN_CATALOG", review.work(1).path("reason").asString())
                assertEquals("NO_SOURCE", review.work(2).path("reason").asString())
                // Closing the browser resumes the same session in the same step; another kind has none.
                val resumed = call(app, "/mihon/personal/current", cookie = readerCookie).tree()
                assertEquals(sessionId, resumed.path("id").asString())
                assertEquals("REVIEW", resumed.path("state").asString())
                assertEquals(204, call(app, "/mihon/server/current", cookie = admin).statusCode())
                // Another account never sees the session.
                assertEquals(404, call(app, "/mihon/personal/$sessionId", cookie = admin).statusCode())
                assertEquals(404, call(app, "/mihon/server/$sessionId", cookie = admin).statusCode())
                // Pending works block the confirmation until chosen or skipped.
                assertEquals(409, call(app, "/mihon/personal/$sessionId/confirm", "POST", cookie = readerCookie).statusCode())
                val catalog = call(app, "/mihon/personal/catalog?query=ROUND", cookie = readerCookie).tree()
                assertEquals(libraryId, catalog.path(0).path("libraryId").asString())
                call(app, "/mihon/personal/$sessionId/works/1/skip", "POST", """{"skipped":true}""", readerCookie)
                review = call(app, "/mihon/personal/$sessionId/works/2/skip", "POST", """{"skipped":true}""", readerCookie).tree()
                assertEquals("SKIPPED", review.work(2).path("state").asString())
                assertEquals(200, call(app, "/mihon/personal/$sessionId/confirm", "POST", cookie = readerCookie).statusCode())
                val report = waitFor(app, "/mihon/personal/$sessionId", "REPORTED", readerCookie)
                val applied = report.work(0)
                assertEquals("APPLIED", applied.path("state").asString())
                assertEquals(3, applied.path("result").path("chaptersApplied").asInt())
                assertEquals(1, applied.path("result").path("chaptersUnmatched").asInt())
                assertEquals(0, applied.path("result").path("categoriesAdded").asInt())
                assertEquals(
                    "PENDING",
                    applied
                        .path("links")
                        .path(0)
                        .path("state")
                        .asString(),
                )

                // Merged into the reader's own collection only.
                val personal = app.get(PersonalLibraryStore::class.java)
                assertTrue(personal.contains(readerId, libraryId))
                assertEquals(1, personal.categories(readerId).size)
                assertEquals(setOf(personal.categories(readerId).single().id), personal.memberships(readerId)[libraryId])
                val progress =
                    app.get(ReadingProgressStore::class.java).work(readerId, "test.kotlin", "9007199254740993").associateBy {
                        it.chapter.chapterId
                    }
                assertEquals(ReadingState.READ, progress.getValue("chapter-1").state)
                assertEquals(12, progress.getValue("chapter-2").position?.sourcePage)
                assertEquals(ReadingState.READ, progress.getValue("chapter-3").state)
                val history = app.get<ReadingHistoryStore>()
                assertEquals(null, history.entry(readerId, libraryId))

                fun importHistory(vararg records: MihonHistory) {
                    val chapter = MihonChapter("/chapter/chapter-2", "Capítulo 2", lastPageRead = 12, chapterNumber = 2f)
                    val work =
                        MihonWork(
                            source = UPSTREAM,
                            url = "/manga/9007199254740993",
                            title = "Backup title",
                            chapters = listOf(chapter, MihonChapter("/chapter/chapter-1", "Capítulo 1", read = true, chapterNumber = 1f)),
                            history = records.toList(),
                        )
                    val imported = upload(app, "/mihon/personal", backup(work), readerCookie)
                    assertEquals(201, imported.statusCode(), imported.body())
                    val path = "/mihon/personal/${imported.tree().path("id").asString()}"
                    waitFor(app, path, "REVIEW", readerCookie)
                    assertEquals(200, call(app, "$path/confirm", "POST", cookie = readerCookie).statusCode())
                    waitFor(app, path, "REPORTED", readerCookie)
                }
                importHistory(MihonHistory("/chapter/chapter-1", 100), MihonHistory("/chapter/chapter-2", 200))
                assertEquals("chapter-2", history.entry(readerId, libraryId)?.chapter?.chapterId)
                assertEquals(200L, history.entry(readerId, libraryId)?.readAt)
                importHistory(MihonHistory("/chapter/chapter-1", 199))
                assertEquals("chapter-2", history.entry(readerId, libraryId)?.chapter?.chapterId)
                importHistory(MihonHistory("/chapter/chapter-1", 300))
                assertEquals("chapter-1", history.entry(readerId, libraryId)?.chapter?.chapterId)
                assertEquals(300L, history.entry(readerId, libraryId)?.readAt)
                val adminId = call(app, "/me", cookie = admin).tree().path("id").asString()
                assertFalse(personal.contains(adminId, libraryId))
                assertTrue(app.get(ReadingProgressStore::class.java).work(adminId, "test.kotlin", "9007199254740993").isEmpty())

                // Export of the reader's collection: the same upstream identities, without credentials.
                val preview = call(app, "/mihon/export", cookie = readerCookie).tree()
                assertTrue(preview.path(0).path("exportable").asBoolean())
                val exported =
                    http.send(
                        HttpRequest.newBuilder(URI("${app.base}/api/mihon/export/file")).header("Cookie", readerCookie).build(),
                        HttpResponse.BodyHandlers.ofByteArray(),
                    )
                assertEquals(200, exported.statusCode())
                assertEquals("no-store", exported.headers().firstValue("Cache-Control").orElse(""))
                val back = codec.read(ByteArrayInputStream(exported.body()), 10_000_000)
                val work = back.works.single()
                assertEquals(UPSTREAM, work.source)
                assertEquals("/manga/9007199254740993", work.url)
                assertEquals(
                    mapOf("/chapter/chapter-3" to true, "/chapter/chapter-2" to false, "/chapter/chapter-1" to true),
                    work.chapters.associate { it.url to it.read },
                )
                assertEquals(12, work.chapters.first { it.url == "/chapter/chapter-2" }.lastPageRead)
                assertEquals(listOf(MihonHistory("/chapter/chapter-1", 300)), work.history)
                assertEquals(204, call(app, "/me/reading-history/$libraryId", "DELETE", cookie = readerCookie).statusCode())
                val withoutHistory =
                    http.send(
                        HttpRequest.newBuilder(URI("${app.base}/api/mihon/export/file")).header("Cookie", readerCookie).build(),
                        HttpResponse.BodyHandlers.ofByteArray(),
                    )
                val cleaned = codec.read(ByteArrayInputStream(withoutHistory.body()), 10_000_000).works.single()
                assertTrue(cleaned.history.isEmpty())
                assertEquals(work.chapters, cleaned.chapters)
                assertEquals(listOf("lendo"), back.categories.map { it.name })
                assertTrue(back.trackerTokens.bySyncId.isEmpty())
                // The administrator exports an empty collection: the export never chooses another account.
                val adminBytes =
                    http.send(
                        HttpRequest.newBuilder(URI("${app.base}/api/mihon/export/file")).header("Cookie", admin).build(),
                        HttpResponse.BodyHandlers.ofByteArray(),
                    )
                val adminExport = codec.read(ByteArrayInputStream(adminBytes.body()), 10_000_000)
                assertTrue(adminExport.works.isEmpty())

                // Server import: existing works are kept, personal data is ignored and only session offers install.
                val server = upload(app, "/mihon/server", file, admin)
                assertEquals(201, server.statusCode(), server.body())
                val serverId = server.tree().path("id").asString()
                val serverReview = waitFor(app, "/mihon/server/$serverId", "REVIEW", admin)
                assertEquals(
                    libraryId,
                    serverReview
                        .work(0)
                        .path("target")
                        .path("libraryId")
                        .asString(),
                )
                assertEquals(0, serverReview.path("credentials").size())
                assertEquals(403, call(app, "/mihon/server/$serverId/offers/not-offered/install", "POST", cookie = admin).statusCode())
                call(app, "/mihon/server/$serverId/works/1/skip", "POST", """{"skipped":true}""", admin)
                call(app, "/mihon/server/$serverId/works/2/skip", "POST", """{"skipped":true}""", admin)
                assertEquals(200, call(app, "/mihon/server/$serverId/confirm", "POST", cookie = admin).statusCode())
                val serverReport = waitFor(app, "/mihon/server/$serverId", "REPORTED", admin)
                assertEquals("APPLIED", serverReport.work(0).path("state").asString())
                assertFalse(personal.contains(adminId, libraryId))
            }
        }
    }

    private companion object {
        const val UPSTREAM = 4242L
    }
}
