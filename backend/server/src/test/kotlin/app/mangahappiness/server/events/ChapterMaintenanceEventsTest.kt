package app.mangahappiness.server.events

import app.mangahappiness.application.stores.ChapterMaintenanceStore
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Chapter maintenance notices: only the revision, only for administrators, the current one on every
 * connection and at most one per tick, for runs of every kind.
 */
@Timeout(120)
class ChapterMaintenanceEventsTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()

    private class Received(
        val name: String,
        val data: String,
        /** When it arrived, by [System.nanoTime]. */
        val at: Long = System.nanoTime(),
    )

    /** Every event of the stream of [cookie]. */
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
                            line.startsWith("data:") -> events.add(Received(name, line.removePrefix("data:")))
                        }
                    }
                }
            }

        /** The data of the next `chapter-maintenance` event, failing after five seconds without one. */
        fun maintenance(): String = received().data

        /** The next `chapter-maintenance` event, failing after [seconds] without one. */
        fun received(seconds: Long = 5): Received {
            while (true) {
                val event = checkNotNull(events.poll(seconds, TimeUnit.SECONDS)) { "no chapter-maintenance event" }
                if (event.name == "chapter-maintenance") return event
            }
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
    fun `administrators get the maintenance revision on connecting and on every change, curators never`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val created = app.call("/users", admin, "POST", """{"username":"caio","password":"caio-password","role":"curator"}""")
            assertEquals(200, created.statusCode(), created.body())
            val curator = TestSessions.signIn("${app.base}/api", "/auth/login", "caio", "caio-password")
            Stream(app, admin).use { adminStream ->
                Stream(app, curator).use { curatorStream ->
                    // A (re)connection gets the current revision at once: none before the first run.
                    assertEquals("""{"revision":0}""", adminStream.maintenance())
                    val started =
                        app.call(
                            "/automation/chapter-maintenance/image-format",
                            admin,
                            "POST",
                            """{"format":"WEBP","quality":80,"categoryIds":[]}""",
                        )
                    assertEquals(201, started.statusCode(), started.body())
                    val notice = TestJson.readTree(adminStream.maintenance())
                    assertEquals(listOf("revision"), notice.propertyNames())
                    assertTrue(notice.path("revision").asLong() > 0)
                    // The run without chapters completes; the stream follows it to the latest revision.
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
                    var latest = notice.path("revision").asLong()
                    while (latest <
                        app.components.chapterMaintenance.administration
                            .revision()
                    ) {
                        check(System.nanoTime() < deadline) { "the stream did not reach the latest revision" }
                        latest = TestJson.readTree(adminStream.maintenance()).path("revision").asLong()
                    }
                    assertEquals(
                        app.components.chapterMaintenance.administration
                            .revision(),
                        latest,
                    )
                    Thread.sleep(1500)
                    assertTrue(curatorStream.events.none { it.name == "chapter-maintenance" })
                }
            }
            // A new connection gets the current revision again.
            Stream(app, admin).use { reconnected ->
                val revision =
                    app.components.chapterMaintenance.administration
                        .revision()
                assertEquals("""{"revision":$revision}""", reconnected.maintenance())
            }
        }
    }

    @Test
    fun `the revision changes with every image, so a chapter in progress sends several events`() {
        val downloads = Files.createDirectories(directory.resolve("downloads")).toRealPath()
        val first = AtomicLong()
        val last = AtomicLong()
        // Every image takes half a second, so the eight images of the chapter span several ticks of the stream.
        val engine =
            TestImageEngines.HeaderOnly { _, _ ->
                first.compareAndSet(0, System.nanoTime())
                Thread.sleep(500)
                last.set(System.nanoTime())
            }
        TestServer.start(directory, downloads, images = TestImageEngines.using(engine)).use { app ->
            val admin = TestSessions.cookie(app)
            ReadingLibraryFixture(app, downloads).also { it.install() }.complete("job-1", "chapter-1", cbz = false, imageCount = 8)
            val administration = app.components.chapterMaintenance.administration
            Stream(app, admin).use { stream ->
                assertEquals("""{"revision":0}""", stream.maintenance())
                val started =
                    app.call(
                        "/automation/chapter-maintenance/image-format",
                        admin,
                        "POST",
                        """{"format":"JPEG","quality":80,"categoryIds":[]}""",
                    )
                assertEquals(201, started.statusCode(), started.body())
                val received = mutableListOf<Received>()
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
                val store = app.get(ChapterMaintenanceStore::class.java)
                while (store.active() != null || received.lastOrNull()?.revision() != administration.revision()) {
                    check(System.nanoTime() < deadline) { "the run did not end" }
                    // The worker starts only after the startup manifest upgrade and while no download is
                    // processing, which can take longer than a few seconds on a slow machine.
                    received += stream.received(seconds = 30)
                }
                assertEquals(8, engine.renders)
                // While the chapter was converting, only the in-memory progress changed the revision.
                val during = received.filter { it.at > first.get() && it.at < last.get() }
                assertTrue(during.size >= 2, "events during the chapter: ${during.size}")
                val revisions = received.map { it.revision() }
                assertEquals(revisions.sorted().distinct(), revisions, "the revision only grows")
            }
        }
    }

    @Test
    fun `a container chapter in progress sends events, at most one per tick, until the run ends`() {
        val downloads = Files.createDirectories(directory.resolve("downloads")).toRealPath()
        TestServer.start(directory, downloads).use { app ->
            val admin = TestSessions.cookie(app)
            ReadingLibraryFixture(app, downloads).also { it.install() }.complete("job-1", "chapter-1", cbz = false, imageCount = 8)
            val administration = app.components.chapterMaintenance.administration
            val service = app.components.chapterMaintenance.service
            Stream(app, admin).use { stream ->
                assertEquals("""{"revision":0}""", stream.maintenance())
                // The worker cannot swap the chapter in while the guard is held: the chapter stays in progress.
                val release = CountDownLatch(1)
                val holding = CountDownLatch(1)
                val holder =
                    Thread {
                        app.components.downloads.chapterGuard.locked("job-1") {
                            holding.countDown()
                            release.await(60, TimeUnit.SECONDS)
                        }
                    }.also(Thread::start)
                assertTrue(holding.await(30, TimeUnit.SECONDS))
                val received = mutableListOf<Received>()
                try {
                    val started = app.call("/automation/chapter-maintenance/container", admin, "POST", """{"target":"CBZ"}""")
                    assertEquals(201, started.statusCode(), started.body())
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
                    while (service.progress()?.downloadId != "job-1") {
                        check(System.nanoTime() < deadline) { "the chapter did not start" }
                        Thread.sleep(10)
                    }
                    // While the chapter is in progress, the stream catches up with the revision of the chapter's files.
                    val blocked = System.nanoTime()
                    while (received.lastOrNull()?.revision() != administration.revision()) {
                        check(System.nanoTime() < deadline) { "the stream did not follow the chapter in progress" }
                        received += stream.received(seconds = 30)
                    }
                    assertTrue(service.progress()?.downloadId == "job-1", "the event arrived while the chapter was in progress")
                    // Nothing changes while the chapter waits, so nothing more is sent.
                    Thread.sleep(2_500)
                    val during = received.count { it.at >= blocked } + stream.events.count { it.name == "chapter-maintenance" }
                    val ticks = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - blocked) + 1
                    assertTrue(during <= ticks, "$during events in $ticks ticks")
                    assertTrue(stream.events.none { it.name == "chapter-maintenance" }, "no event without a change")
                } finally {
                    release.countDown()
                    holder.join(60_000)
                }
                val store = app.get(ChapterMaintenanceStore::class.java)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
                while (store.active() != null || received.lastOrNull()?.revision() != administration.revision()) {
                    check(System.nanoTime() < deadline) { "the run did not end" }
                    received += stream.received(seconds = 30)
                }
                assertEquals(
                    "COMPLETED",
                    administration
                        .overview()
                        .container
                        ?.run
                        ?.state
                        ?.name,
                )
                val revisions = received.map { it.revision() }
                assertEquals(revisions.sorted().distinct(), revisions, "the revision only grows")
                // At most one event per tick of the stream.
                val gaps = received.zipWithNext { a, b -> TimeUnit.NANOSECONDS.toMillis(b.at - a.at) }
                assertTrue(gaps.all { it >= 500 }, "gaps between events: $gaps")
            }
        }
    }

    private fun Received.revision(): Long = TestJson.readTree(data).path("revision").asLong()
}
