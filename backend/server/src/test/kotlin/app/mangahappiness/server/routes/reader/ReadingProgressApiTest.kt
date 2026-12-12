package app.mangahappiness.server.routes.reader

import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.SourceLifecycleOperation
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationKind
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationPhase
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.RunnerFixture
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
import java.nio.file.Path
import java.time.Duration

@Timeout(120)
class ReadingProgressApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()

    private fun start(): TestServer = TestServer.start(directory)

    private fun TestServer.call(
        path: String,
        cookie: String?,
        method: String = "GET",
        body: String? = null,
    ): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI(base + path)).timeout(Duration.ofSeconds(30))
        if (cookie != null) builder.header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        if (method != "GET") builder.header("Origin", base)
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.tree(): JsonNode = TestJson.readTree(body())

    private fun HttpResponse<String>.fresh(): HttpResponse<String> {
        assertTrue(headers().firstValue("Cache-Control").orElse("").contains("no-store"), "progress must not be cached")
        return this
    }

    private fun TestServer.user(
        admin: String,
        name: String,
        role: String,
    ): String {
        val created = call("/api/users", admin, "POST", """{"username":"$name","password":"$name-password","role":"$role"}""")
        assertEquals(200, created.statusCode(), created.body())
        return TestSessions.signIn("$base/api", "/auth/login", name, "$name-password")
    }

    private fun position(
        page: Int,
        base: Long,
        chapter: String = "c-1",
    ) =
        """{"sourceId":"toon","mangaId":"18446744073709551615","chapterId":"$chapter","sourcePage":$page,"part":1,"imageIndex":$page,"baseRevision":$base}"""

    @Test
    fun `all roles manage only their own history and deletions preserve progress`() {
        start().use { app ->
            val admin = TestSessions.signIn("${app.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val reader = app.user(admin, "ana", "reader")
            val curator = app.user(admin, "bia", "curator")
            val user = app.get<UserStore>().users().single { it.role == UserRole.READER }
            val work = Manga(SourceReference("toon", "18446744073709551615", "{}"), "Work")
            val chapter = Chapter(SourceReference("toon", "c-1", "{}"), work.reference.id, "First chapter", "1")
            val entry = app.get<LibraryRepository>().add(CatalogSnapshot(MangaDetails(work, listOf(chapter)), 100))
            app.get<PersonalLibraryStore>().add(user.id, setOf(entry.libraryId))
            val history = "/api/me/reading-history"
            val progress = "/api/me/reading-progress?sourceId=toon&mangaId=18446744073709551615"
            val item = "$history/${entry.libraryId}"

            assertEquals(401, app.call(history, null).statusCode())
            assertEquals(401, app.call(history, null, "DELETE").statusCode())
            assertEquals(401, app.call(item, null, "DELETE").statusCode())
            for (cookie in listOf(admin, curator, reader)) {
                assertEquals(200, app.call(history, cookie).fresh().statusCode())
                assertEquals(204, app.call(item, cookie, "DELETE").fresh().statusCode())
                assertEquals(204, app.call(history, cookie, "DELETE").fresh().statusCode())
            }
            assertEquals(400, app.call("$history?cursor=invalid", reader).fresh().statusCode())
            assertEquals(200, app.call("/api/me/reading-progress/position", reader, "PUT", position(4, 0)).statusCode())
            assertEquals(
                1,
                app
                    .call(history, reader)
                    .tree()
                    .path("entries")
                    .size(),
            )
            assertEquals(
                0,
                app
                    .call(history, curator)
                    .tree()
                    .path("entries")
                    .size(),
            )
            val saved = app.call(progress, reader).tree()
            assertEquals(204, app.call(item, reader, "DELETE").fresh().statusCode())
            assertEquals(
                0,
                app
                    .call(history, reader)
                    .tree()
                    .path("entries")
                    .size(),
            )
            assertEquals(saved, app.call(progress, reader).tree())

            assertEquals(200, app.call("/api/me/reading-progress/position", reader, "PUT", position(5, 1)).statusCode())
            val advanced = app.call(progress, reader).tree()
            assertEquals(204, app.call(history, reader, "DELETE").fresh().statusCode())
            assertEquals(
                0,
                app
                    .call(history, reader)
                    .tree()
                    .path("entries")
                    .size(),
            )
            assertEquals(advanced, app.call(progress, reader).tree())
        }
    }

    @Test
    fun `status batches see only the signed-in user's local data`() {
        start().use { app ->
            val admin = TestSessions.signIn("${app.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val ana = app.user(admin, "ana", "reader")
            val bia = app.user(admin, "bia", "reader")
            val route = "/api/me/reading-progress/statuses"
            val chapter = """{"sourceId":"toon","mangaId":"18446744073709551615","chapterId":"c-1"}"""
            val batch = """[$chapter,{"sourceId":"toon","mangaId":"18446744073709551615"},{"libraryId":"missing"}]"""
            assertEquals(200, app.call("/api/me/reading-progress/position", ana, "PUT", position(4, 0)).statusCode())
            val known = app.call(route, ana, "POST", batch).fresh()
            assertEquals(200, known.statusCode(), known.body())
            assertEquals(TestJson.readTree("""[["unread","started"],["unread","started"],[]]"""), known.tree())
            assertEquals(TestJson.readTree("[[],[],[]]"), app.call(route, bia, "POST", batch).fresh().tree())
            assertEquals(401, app.call(route, null, "POST", batch).statusCode())
            val oversized = List(101) { chapter }.joinToString(",", "[", "]")
            assertEquals(400, app.call(route, ana, "POST", oversized).fresh().statusCode())
        }
    }

    @Test
    fun `a reader reads and changes only their own progress`() {
        start().use { app ->
            val admin = TestSessions.signIn("${app.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val reader = app.user(admin, "ana", "reader")
            val curator = app.user(admin, "bia", "curator")
            val work = "/api/me/reading-progress?sourceId=toon&mangaId=18446744073709551615"

            val empty = app.call(work, reader).fresh().tree()
            assertEquals(0, empty.path("chapters").size())
            assertEquals("unavailable", empty.path("next").path("kind").asString())

            val saved = app.call("/api/me/reading-progress/position", reader, "PUT", position(4, 0)).fresh()
            assertEquals(200, saved.statusCode(), saved.body())
            assertEquals(
                "reading",
                saved
                    .tree()
                    .path("progress")
                    .path("state")
                    .asString(),
            )
            assertEquals(
                4,
                saved
                    .tree()
                    .path("progress")
                    .path("position")
                    .path("sourcePage")
                    .asInt(),
            )

            val stale = app.call("/api/me/reading-progress/position", reader, "PUT", position(2, 0)).fresh()
            assertEquals(409, stale.statusCode(), stale.body())
            assertEquals("PROGRESS_CONFLICT", stale.tree().path("code").asString())
            assertEquals(
                4,
                stale
                    .tree()
                    .path("progress")
                    .path("position")
                    .path("sourcePage")
                    .asInt(),
            )

            // The curator's own progress is separate, and nothing of the reader shows up there.
            val other = app.call("/api/me/reading-progress/position", curator, "PUT", position(9, 0)).fresh()
            assertEquals(
                1,
                other
                    .tree()
                    .path("progress")
                    .path("revision")
                    .asLong(),
            )

            val completed =
                app.call(
                    "/api/me/reading-progress/complete",
                    reader,
                    "POST",
                    """{"sourceId":"toon","mangaId":"18446744073709551615","chapterId":"c-1","baseRevision":1}""",
                )
            assertEquals(
                "read",
                completed
                    .fresh()
                    .tree()
                    .path("progress")
                    .path("state")
                    .asString(),
            )
            val unread =
                app.call(
                    "/api/me/reading-progress/state",
                    reader,
                    "PUT",
                    """{"sourceId":"toon","mangaId":"18446744073709551615","chapterId":"c-1","read":false}""",
                )
            assertEquals(
                "unread",
                unread
                    .fresh()
                    .tree()
                    .path("progress")
                    .path("state")
                    .asString(),
            )
            assertTrue(
                unread
                    .tree()
                    .path("progress")
                    .path("position")
                    .isNull,
            )

            val invalid = app.call("/api/me/reading-progress/position", reader, "PUT", position(1, 0).replace("\"part\":1", "\"part\":0"))
            assertEquals(400, invalid.statusCode())
            assertEquals("INVALID_PROGRESS_POSITION", invalid.tree().path("code").asString())
            assertEquals(401, app.call(work, null).statusCode())

            // Personal progress grants nothing on downloads, the library or sources.
            assertEquals(
                403,
                app.call("/api/downloads", reader, "POST", """{"sourceId":"toon","mangaId":"1","chapterIds":["c-1"]}""").statusCode(),
            )
            assertEquals(403, app.call("/api/library/toon/18446744073709551615", reader, "PUT", "{}").statusCode())
            assertEquals(403, app.call("/api/source-installations", reader).statusCode())
        }
    }

    @Test
    fun `reader openings admit the next two chapters once for curators and preserve progress`() {
        val data = directory.resolve("business")
        val downloads = directory.resolve("downloads")
        start().use { app ->
            RunnerFixture.install(app, data)
            val fixtures = ReadingLibraryFixture(app, downloads)
            val source = ReadingLibraryFixture.SOURCE
            val work = "manga"
            fixtures.library.add(fixtures.snapshot("Readahead", work, listOf("chapter-3" to "3", "chapter-2" to "2", "chapter-1" to "1")))
            fixtures.complete("first", "chapter-1", cbz = true, imageCount = 8)
            val admin = TestSessions.cookie(app)
            val reader = app.user(admin, "leitor", "reader")
            val blocked = app.user(admin, "caio", "curator")
            val curator = app.user(admin, "ana", "curator")
            val second = app.user(admin, "bia", "curator")

            fun jobs() =
                fixtures.queue
                    .jobs()
                    .filter { it.origin == JobOrigin.READAHEAD }
                    .map { it.chapterId }
                    .sorted()
            val installations = app.get<SourceInstallationStore>()
            val operation =
                SourceLifecycleOperation(
                    "update",
                    source,
                    SourceOperationKind.UPDATE,
                    SourceOperationPhase.PREPARING,
                    ReadingLibraryFixture.REVISION,
                    null,
                    null,
                    null,
                    null,
                    1,
                    1,
                )
            assertTrue(installations.beginOperation(operation))
            val expectedChapters = listOf("chapter-2", "chapter-3")
            for ((cookie, expected) in listOf(
                reader to emptyList(),
                blocked to emptyList(),
                curator to expectedChapters,
                second to expectedChapters,
            )) {
                val opened = app.call("/api/reader/chapters?sourceId=" + source + "&mangaId=" + work + "&chapterId=chapter-1", cookie)
                assertEquals(200, opened.statusCode(), opened.body())
                assertEquals("downloaded", opened.tree().path("origin").asString())
                val position =
                    """{"sourceId":"%s","mangaId":"%s","chapterId":"chapter-1","sourcePage":1,"part":1,"imageIndex":1,"baseRevision":0}"""
                        .format(source, work)
                val saved = app.call("/api/me/reading-progress/position", cookie, "PUT", position).fresh()
                assertEquals(200, saved.statusCode(), saved.body())
                assertEquals(
                    1,
                    saved
                        .tree()
                        .path("progress")
                        .path("revision")
                        .asInt(),
                )
                assertEquals(expected, jobs())
                if (cookie == blocked) {
                    assertTrue(installations.saveOperation(operation.copy(phase = SourceOperationPhase.CANCELLED, revision = 2), 1))
                }
            }
        }
    }
}
