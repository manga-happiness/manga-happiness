package app.mangahappiness.server.events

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
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Chapter import notices: only the revision, only for curators and administrators, the current one on every connection. */
@Timeout(120)
class ImportEventsTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()

    /** The event names and data of the stream of [cookie]. */
    private inner class Stream(
        app: TestServer,
        cookie: String,
    ) : AutoCloseable {
        val events = LinkedBlockingQueue<Pair<String, String>>()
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
                            line.startsWith("data:") -> events.add(name to line.removePrefix("data:"))
                        }
                    }
                }
            }

        /** The revision of the next `imports` event, failing after five seconds without one. */
        fun imports(): Long {
            while (true) {
                val (name, data) = checkNotNull(events.poll(5, TimeUnit.SECONDS)) { "no imports event" }
                if (name == "imports") return TestJson.readTree(data).path("revision").asLong()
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
        body: String = "{}",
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
    fun `curators get the import revision on connecting and on every change, readers never`() {
        TestServer.start(directory).use { app ->
            val admin = TestSessions.cookie(app)
            val created = app.call("/users", admin, "POST", """{"username":"lia","password":"lia-password","role":"reader"}""")
            assertEquals(200, created.statusCode(), created.body())
            val reader = TestSessions.signIn("${app.base}/api", "/auth/login", "lia", "lia-password")
            Stream(app, admin).use { curatorStream ->
                Stream(app, reader).use { readerStream ->
                    val first = curatorStream.imports()
                    // A new draft is a change the other tabs reload for.
                    assertEquals(201, app.call("/imports/chapters", admin, "POST").statusCode())
                    assertTrue(curatorStream.imports() > first)
                    Thread.sleep(1500)
                    assertTrue(readerStream.events.none { it.first == "imports" })
                }
            }
            // A new connection gets the current revision again.
            Stream(app, admin).use { reconnected ->
                assertEquals(
                    app.components.imports.changes
                        .revision(),
                    reconnected.imports(),
                )
            }
        }
    }
}
