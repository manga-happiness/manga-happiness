package app.mangahappiness.infrastructure.runtime.browser

import app.mangahappiness.application.BrowserAccessFailure
import app.mangahappiness.application.BrowserPeer
import app.mangahappiness.infrastructure.runtime.channel.ProcessMessage
import app.mangahappiness.infrastructure.runtime.process.RunnerLaunch
import app.mangahappiness.infrastructure.runtime.solver.FakeSolver
import app.mangahappiness.infrastructure.runtime.solver.FakeSolverLauncher
import app.mangahappiness.infrastructure.runtime.solver.ProcessSolverBridge
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The noVNC bridge over a real unix-domain socket (AF_UNIX works on Windows 10+ as on Linux): a
 * fake RFB peer stands in for x11vnc behind the solver's display.
 */
@Timeout(30)
class VncBrowserTransportTest {
    @TempDir lateinit var directory: Path

    private val closeables = mutableListOf<AutoCloseable>()
    private val toRunner = CopyOnWriteArrayList<JsonObject>()

    @AfterEach
    fun close() {
        closeables.asReversed().forEach { runCatching { it.close() } }
    }

    private fun bridge(vnc: Boolean): ProcessSolverBridge =
        ProcessSolverBridge(
            RunnerLaunch(listOf("runner"), development = true),
            FakeSolverLauncher { FakeSolver(vnc = vnc) },
            directory.resolve("rt"),
        ).also { closeables += it }

    private fun ProcessSolverBridge.receive(
        header: JsonObject,
        generation: Long = 1,
    ) = onMessage(generation, ProcessMessage((header["t"] as JsonPrimitive).content, header, null)) { toRunner += it }

    private fun ProcessSolverBridge.open(
        browser: String,
        intervention: String,
    ) {
        receive(
            buildJsonObject {
                put("t", "open-browser")
                put("browser", browser)
                put("sourceId", "source.a")
                put("sessionId", "session-1")
                put("sessionGeneration", 1)
                put("interventionId", intervention)
                put("url", "https://fixture.invalid/page")
                putJsonObject("identity") {
                    put("userAgent", "UA")
                    put("policy", "fixed")
                }
                put("human", true)
                put("timeoutMs", 60_000)
            },
        )
        eventually { toRunner.any { it["t"] == JsonPrimitive("browser-opened") && it["browser"] == JsonPrimitive(browser) } }
    }

    /** A fake x11vnc listening on [socket]: it greets, then records what the client sends. */
    private inner class RfbPeer(
        socket: Path,
    ) : AutoCloseable {
        val server: ServerSocketChannel =
            ServerSocketChannel.open(StandardProtocolFamily.UNIX).also {
                Files.createDirectories(socket.parent)
                it.bind(UnixDomainSocketAddress.of(socket))
            }
        val received = ByteArrayOutputStream()
        val accepted = CountDownLatch(1)

        @Volatile var client: SocketChannel? = null

        init {
            Thread.ofPlatform().daemon(true).start {
                runCatching {
                    val connection = server.accept()
                    client = connection
                    accepted.countDown()
                    connection.write(ByteBuffer.wrap(GREETING))
                    val buffer = ByteBuffer.allocate(1024)
                    while (true) {
                        buffer.clear()
                        val count = connection.read(buffer)
                        if (count < 0) break
                        synchronized(received) { received.write(buffer.array(), 0, count) }
                    }
                }
            }
        }

        fun bytes(): ByteArray = synchronized(received) { received.toByteArray() }

        override fun close() {
            runCatching { client?.close() }
            runCatching { server.close() }
        }
    }

    private class RecordingPeer : BrowserPeer {
        val received = ByteArrayOutputStream()
        val closed = CountDownLatch(1)

        override fun send(bytes: ByteArray) {
            synchronized(received) { received.write(bytes) }
        }

        override fun close() {
            closed.countDown()
        }

        fun bytes(): ByteArray = synchronized(received) { received.toByteArray() }
    }

    private fun eventually(
        timeout: Duration = Duration.ofSeconds(10),
        condition: () -> Boolean,
    ) {
        val end = System.nanoTime() + timeout.toNanos()
        while (!condition()) {
            check(System.nanoTime() < end) { "Condition not reached in time" }
            Thread.sleep(10)
        }
    }

    @Test
    fun `an authorized desktop relays RFB bytes both ways and closes with its browser`() {
        val bridge = bridge(vnc = true)
        bridge.open("b1", "i1")
        val transport = VncBrowserTransport(bridge)
        assertFalse(transport.available("i1", "session-1", 1))
        val rfb = RfbPeer(bridge.socketPath("b1")).also { closeables += it }
        assertTrue(transport.available("i1", "session-1", 1))
        val peer = RecordingPeer()

        val pipe = transport.connect("i1", "session-1", 1, peer)
        assertTrue(rfb.accepted.await(5, TimeUnit.SECONDS))
        eventually { peer.bytes().contentEquals(GREETING) }
        pipe.send("RFB 003.008\n".toByteArray())
        pipe.send(byteArrayOf(1, 2, 3))
        eventually { rfb.bytes().size == 15 }
        assertArrayEquals("RFB 003.008\n".toByteArray() + byteArrayOf(1, 2, 3), rfb.bytes())

        bridge.receive(
            buildJsonObject {
                put("t", "close-browser")
                put("browser", "b1")
            },
        )
        assertTrue(peer.closed.await(5, TimeUnit.SECONDS), "the desktop closes with its browser")
        assertThrows(BrowserAccessFailure::class.java) { transport.connect("i1", "session-1", 1, RecordingPeer()) }
    }

    @Test
    fun `a different session generation, intervention or session is refused`() {
        val bridge = bridge(vnc = true)
        bridge.open("b1", "i1")
        val rfb = RfbPeer(bridge.socketPath("b1")).also { closeables += it }
        val transport = VncBrowserTransport(bridge)
        for ((intervention, session, generation) in listOf(
            Triple("i1", "session-1", 2L),
            Triple("i2", "session-1", 1L),
            Triple("i1", "other", 1L),
        )) {
            val failure =
                assertThrows(BrowserAccessFailure::class.java) { transport.connect(intervention, session, generation, RecordingPeer()) }
            assertEquals("BROWSER_UNAVAILABLE", failure.code)
        }
        assertEquals(1L, rfb.accepted.count, "nothing reached the display")
    }

    @Test
    fun `a socket the solver did not open for that browser is never reached`() {
        // The browser has no display (vnc false), yet something listens where its socket would be.
        val bridge = bridge(vnc = false)
        bridge.open("b1", "i1")
        val impostor = RfbPeer(bridge.socketPath("b1")).also { closeables += it }
        val other = RfbPeer(bridge.socketPath("other")).also { closeables += it }
        val transport = VncBrowserTransport(bridge)
        assertFalse(transport.available("i1", "session-1", 1))
        assertThrows(BrowserAccessFailure::class.java) { transport.connect("i1", "session-1", 1, RecordingPeer()) }
        assertThrows(BrowserAccessFailure::class.java) { transport.connect("other", "session-1", 1, RecordingPeer()) }
        assertEquals(1L, impostor.accepted.count)
        assertEquals(1L, other.accepted.count)
    }

    @Test
    fun `the browser of an ended runner generation is refused`() {
        val bridge = bridge(vnc = true)
        bridge.open("b1", "i1")
        val rfb = RfbPeer(bridge.socketPath("b1")).also { closeables += it }
        bridge.onGenerationEnd(1)
        assertThrows(BrowserAccessFailure::class.java) { VncBrowserTransport(bridge).connect("i1", "session-1", 1, RecordingPeer()) }
        assertEquals(1L, rfb.accepted.count)
    }

    private companion object {
        val GREETING = "RFB 003.008\n".toByteArray()
    }
}
