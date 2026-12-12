package app.mangahappiness.server.events

import app.mangahappiness.application.models.HistoryRecord
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.services.ReadingHistoryService
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.user.UserRole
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
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Log notices: revisions only, for administrators only, at most one per tick. */
@Timeout(90)
class LogEventsTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()
    private val logger = LoggerFactory.getLogger("app.mangahappiness.test.events")

    private class Received(
        val name: String,
        val data: String,
        val at: Long,
    )

    /** Every event of the stream of [cookie], with its data and arrival time. */
    private inner class Stream(
        app: TestServer,
        cookie: String,
    ) : AutoCloseable {
        val events = LinkedBlockingQueue<Received>()
        private val response =
            http.send(
                HttpRequest.newBuilder(URI(app.base + "/api/events")).header("Cookie", cookie).build(),
                HttpResponse.BodyHandlers.ofLines(),
            )
        private val reader =
            Thread.ofVirtual().start {
                runCatching {
                    var name = ""
                    response.body().forEach { line ->
                        when {
                            line.startsWith("event:") -> name = line.removePrefix("event:").trim()
                            line.startsWith("data:") -> events.add(Received(name, line.removePrefix("data:"), System.nanoTime()))
                        }
                    }
                }
            }

        fun logs(seconds: Long): List<Received> {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
            val found = mutableListOf<Received>()
            while (System.nanoTime() < deadline) {
                val event = events.poll(100, TimeUnit.MILLISECONDS) ?: continue
                if (event.name == "logs") found += event
            }
            return found
        }

        override fun close() {
            reader.interrupt()
            response.body().close()
        }
    }

    private fun TestServer.call(
        path: String,
        cookie: String,
        method: String,
        body: String,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base/api$path"))
                .header("Cookie", cookie)
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    @Test
    fun `reading history publishes only the account revision`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val created = app.call("/users", admin, "POST", """{"username":"ana","password":"ana-password","role":"reader"}""")
            assertEquals(200, created.statusCode())
            val reader = TestSessions.signIn("${app.base}/api", "/auth/login", "ana", "ana-password")
            val user = app.get<UserStore>().users().single { it.role == UserRole.READER }
            val manga = Manga(SourceReference("source", "work", "{}"), "Work")
            val work = app.get<LibraryRepository>().add(CatalogSnapshot(MangaDetails(manga, emptyList()), 10))
            app.get<PersonalLibraryStore>().add(user.id, setOf(work.libraryId))
            val history = app.get<ReadingHistoryService>()

            fun Stream.revision(): String {
                while (true) {
                    val event = checkNotNull(events.poll(5, TimeUnit.SECONDS))
                    if (event.name == "reading-history") return event.data
                }
            }
            Stream(app, admin).use { adminEvents ->
                Stream(app, reader).use { readerEvents ->
                    assertEquals("""{"revision":0}""", adminEvents.revision())
                    assertEquals("""{"revision":0}""", readerEvents.revision())
                    history.merge(user.id, HistoryRecord(work.libraryId, ChapterIdentity("source", "work", "chapter"), null, null, 20))
                    assertEquals("""{"revision":1}""", readerEvents.revision())
                    history.clear(user.id)
                    assertEquals("""{"revision":2}""", readerEvents.revision())
                    assertTrue(adminEvents.events.none { it.name == "reading-history" })
                }
            }
        }
    }

    @Test
    fun `chapter updates publish just a revision to accounts with the work`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val readers =
                listOf("ana", "bia").associateWith { name ->
                    val created = app.call("/users", admin, "POST", """{"username":"$name","password":"$name-password","role":"reader"}""")
                    assertEquals(200, created.statusCode())
                    TestSessions.signIn("${app.base}/api", "/auth/login", name, "$name-password")
                }
            val owner = app.get<UserStore>().users().single { it.username.value == "ana" }
            val fixture = ReadingLibraryFixture(app, directory.resolve("downloads"))
            fixture.install()
            val work = fixture.library.add(fixture.snapshot("Work", "manga", listOf("c1" to "1")))
            app.get<PersonalLibraryStore>().add(owner.id, setOf(work.libraryId))

            fun Stream.update(): String {
                while (true) {
                    val event = checkNotNull(events.poll(5, TimeUnit.SECONDS))
                    if (event.name == "updates") return event.data
                }
            }

            Stream(app, readers.getValue("ana")).use { ownerEvents ->
                Stream(app, readers.getValue("bia")).use { otherEvents ->
                    assertEquals("""{"revision":0}""", ownerEvents.update())
                    assertEquals("""{"revision":0}""", otherEvents.update())
                    val latest = fixture.snapshot("Work", "manga", listOf("c2" to "2", "c1" to "1"))
                    fixture.library.refreshSnapshot(work.identity, work.membershipRevision, latest, DiscoveryOrigin.SCHEDULED, "run-1")
                    assertEquals("""{"revision":1}""", ownerEvents.update())
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                    while (System.nanoTime() < deadline) {
                        assertFalse(otherEvents.events.poll(100, TimeUnit.MILLISECONDS)?.name == "updates")
                    }
                }
            }
        }
    }

    @Test
    fun `administrators get at most one revision per tick and curators none`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            app.call("/users", admin, "POST", """{"username":"caio","password":"caio-password","role":"curator"}""")
            val curator = TestSessions.signIn("${app.base}/api", "/auth/login", "caio", "caio-password")
            Stream(app, admin).use { adminStream ->
                Stream(app, curator).use { curatorStream ->
                    // A (re)connection gets the current revision at once, so a restart is noticed.
                    assertTrue(adminStream.logs(2).isNotEmpty())
                    Thread.sleep(500)
                    adminStream.events.clear()
                    // A burst inside a few ticks.
                    repeat(3) {
                        repeat(300) { logger.info("burst line $it") }
                        Thread.sleep(400)
                    }
                    val notices = adminStream.logs(3)
                    assertTrue(notices.isNotEmpty())
                    assertTrue(notices.size <= 5, "${notices.size} notices")
                    notices.zipWithNext().forEach { (first, second) ->
                        assertTrue(second.at - first.at >= TimeUnit.MILLISECONDS.toNanos(800), "two notices within one tick")
                    }
                    val revision = TestJson.readTree(notices.last().data)
                    assertEquals(setOf("revision"), revision.element.let { (it as kotlinx.serialization.json.JsonObject).keys })
                    assertTrue(revision.path("revision").asLong() > 0)
                    assertFalse(notices.any { it.data.contains("burst line") })
                    assertTrue(curatorStream.events.none { it.name == "logs" })
                }
            }
        }
    }

    @Test
    fun `a demoted administrator stops getting notices from the next session check`() {
        TestServer.start(directory, properties = mapOf("manga.events-session-check-seconds" to "1")).use { app ->
            val admin = TestSessions.cookie(app)
            val created = app.call("/users", admin, "POST", """{"username":"beto","password":"beto-password","role":"admin"}""")
            val id = TestJson.readTree(created.body()).path("id").asString()
            val beto = TestSessions.signIn("${app.base}/api", "/auth/login", "beto", "beto-password")
            Stream(app, beto).use { stream ->
                logger.info("before demotion")
                assertTrue(stream.logs(3).isNotEmpty())
                assertEquals(200, app.call("/users/$id", admin, "PUT", """{"role":"curator"}""").statusCode())
                Thread.sleep(2500)
                stream.events.clear()
                repeat(10) {
                    logger.info("after demotion $it")
                    Thread.sleep(200)
                }
                assertTrue(stream.logs(2).isEmpty())
            }
        }
    }
}
