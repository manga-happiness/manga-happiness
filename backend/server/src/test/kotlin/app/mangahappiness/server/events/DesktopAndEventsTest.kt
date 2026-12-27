package app.mangahappiness.server.events

import app.mangahappiness.application.BrowserAccessFailure
import app.mangahappiness.application.BrowserPeer
import app.mangahappiness.application.BrowserPipe
import app.mangahappiness.application.models.SessionClient
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.session
import app.mangahappiness.server.security.SessionCookies
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.readBytes
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient.newHttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.net.http.WebSocketHandshakeException
import java.nio.file.Path
import java.util.concurrent.CompletionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@Timeout(60)
class DesktopAndEventsTest {
    @TempDir lateinit var directory: Path

    private val ticket = "t".repeat(48)

    @Test
    fun `the desktop relays binary frames both ways and closes the runner side`() {
        val dispatcher = Executors.newVirtualThreadPerTaskExecutor().asCoroutineDispatcher()
        val closed = CountDownLatch(1)
        val connected = AtomicBoolean()
        val server =
            embeddedServer(CIO, port = 0, host = "127.0.0.1") {
                install(WebSockets)
                routing {
                    desktopRelay(dispatcher) { id, given, peer ->
                        if (id != "fixture:desktop" || given != ticket) throw BrowserAccessFailure("INTERVENTION_EXPIRED")
                        connected.set(true)
                        // The runner side echoes each frame with its bytes reversed.
                        object : BrowserPipe {
                            override fun send(bytes: ByteArray) = peer.send(bytes.reversedArray())

                            override fun close() = closed.countDown()
                        }
                    }
                }
            }.start(wait = false)
        val client = HttpClient(Java) { install(io.ktor.client.plugins.websocket.WebSockets) }
        try {
            val port =
                runBlocking {
                    server.engine
                        .resolvedConnectors()
                        .first()
                        .port
                }
            runBlocking {
                withTimeout(20_000) {
                    client.webSocket("ws://127.0.0.1:$port/api/interventions/fixture:desktop/desktop?ticket=$ticket") {
                        val payload = byteArrayOf(0, 42, -1, 7)
                        send(Frame.Binary(true, payload))
                        val answer = incoming.receive() as Frame.Binary
                        assertArrayEquals(payload.reversedArray(), answer.readBytes())
                    }
                    client.webSocket("ws://127.0.0.1:$port/api/interventions/fixture:desktop/desktop?ticket=${"x".repeat(48)}") {
                        assertEquals(CloseReason.Codes.VIOLATED_POLICY, closeReason.await()?.knownReason)
                    }
                }
            }
            assertTrue(connected.get())
            assertTrue(closed.await(10, TimeUnit.SECONDS), "leaving the desktop closes the runner side")
        } finally {
            client.close()
            server.stop(0, 0)
            dispatcher.close()
        }
    }

    @Test
    fun `the desktop handshake needs a curator session and events follow the role`() {
        TestServer.start(directory).use { server ->
            val admin = TestSessions.signIn("${server.base}/api", "/setup", TestSessions.ADMIN, TestSessions.PASSWORD)
            val readerUser =
                server.components.accounts.userManagement
                    .create("leitor", "leitor-password", "reader")
            val reader = "${SessionCookies.NAME}=${server.components.accounts.authentication.open(
                readerUser,
                SessionClient("127.0.0.1"),
            ).token}"
            val http = newHttpClient()
            val desktop = URI(server.base.replace("http", "ws") + "/api/interventions/unknown/desktop?ticket=$ticket")
            for ((cookie, status) in listOf(null to 401, reader to 403)) {
                val builder = http.newWebSocketBuilder()
                if (cookie != null) builder.header("Cookie", cookie)
                val failure =
                    runCatching { builder.buildAsync(desktop, object : WebSocket.Listener {}).join() }.exceptionOrNull()
                val handshake = (failure as? CompletionException)?.cause as? WebSocketHandshakeException
                assertEquals(
                    status,
                    handshake?.response?.statusCode(),
                    "desktop handshake with ${cookie?.let { "reader" } ?: "no session"}",
                )
            }

            val adminEvents = EventStream(server, admin)
            val readerEvents = EventStream(server, reader)
            try {
                assertEquals("snapshot", adminEvents.next())
                assertEquals("source-management", adminEvents.next())
                assertEquals("imports", adminEvents.next())
                assertEquals("library-update-errors", adminEvents.next())
                // Wait for both streams to take their initial library revision before changing it.
                assertEquals("chapter-status", adminEvents.next())
                assertEquals("chapter-status", readerEvents.next())
                server.components.library.changes
                    .changed()
                for (events in listOf(adminEvents, readerEvents)) {
                    assertEquals("chapter-status", events.next(skip = setOf("reading-history", "updates")))
                    assertEquals("library", events.next())
                }
                // A run that starts changes what the update errors page offers, for curators and administrators.
                server.components.persistence
                    .component<ChapterCheckStore>()
                    .start("run", DiscoveryOrigin.MANUAL, null, 1)
                assertEquals("library-update-errors", adminEvents.next(skip = setOf("reading-history", "updates")))
                server.components.library.changes
                    .changed()
                assertEquals("library", readerEvents.next(skip = setOf("chapter-status", "reading-history", "updates")))
                assertFalse(
                    readerEvents.seen.any { it in setOf("snapshot", "source-management", "imports", "library-update-errors") },
                    "reader saw ${readerEvents.seen}",
                )
            } finally {
                adminEvents.close()
                readerEvents.close()
            }
        }
    }

    /** The names of the events the stream sends to [cookie], read on a background thread. */
    private class EventStream(
        server: TestServer,
        cookie: String,
    ) : AutoCloseable {
        private val names = LinkedBlockingQueue<String>()
        val seen = mutableListOf<String>()
        private val response: HttpResponse<java.util.stream.Stream<String>> =
            newHttpClient().send(
                HttpRequest
                    .newBuilder(URI(server.base + "/api/events"))
                    .header("Cookie", cookie)
                    .header("Accept-Encoding", "gzip, br")
                    .build(),
                HttpResponse.BodyHandlers.ofLines(),
            )
        private val reader =
            Thread.ofVirtual().start {
                runCatching {
                    response.body().forEach { line ->
                        if (line.startsWith("event:")) names.add(line.removePrefix("event:").trim())
                    }
                }
            }

        init {
            assertEquals(200, response.statusCode())
            assertEquals("text/event-stream", response.headers().firstValue("Content-Type").orElse(""))
            assertTrue(response.headers().firstValue("Content-Encoding").isEmpty)
        }

        /**
         * The next event other than a log notice (whenever the backend logs), a chapter maintenance notice
         * (sent on connecting) or one of [skip].
         */
        fun next(skip: Set<String> = emptySet()): String {
            while (true) {
                val name = checkNotNull(names.poll(10, TimeUnit.SECONDS)) { "no event within 10 s" }.also { seen += it }
                if (name != "logs" && name != "chapter-maintenance" && name !in skip) return name
            }
        }

        override fun close() {
            reader.interrupt()
            response.body().close()
        }
    }
}
