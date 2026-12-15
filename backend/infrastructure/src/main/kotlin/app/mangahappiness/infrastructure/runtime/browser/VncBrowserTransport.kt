package app.mangahappiness.infrastructure.runtime.browser

import app.mangahappiness.application.BrowserAccessFailure
import app.mangahappiness.application.BrowserPeer
import app.mangahappiness.application.BrowserPipe
import app.mangahappiness.application.BrowserTransport
import app.mangahappiness.infrastructure.runtime.solver.SolverVncTarget
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The intervention desktop: a byte relay between the noVNC WebSocket and the RFB unix socket of
 * the solver's x11vnc, without websockify. Only a browser the solver bridge reports open for that
 * intervention, session and session generation, with a display it started, is reachable; the
 * socket path is derived from the browser id, never from the request. Other local users cannot
 * open the socket (owner and application group only, set by the solver). The connection closes
 * with the browser.
 */
class VncBrowserTransport(
    private val targets: VncTargets,
) : BrowserTransport {
    /** What the transport needs from the solver bridge. */
    interface VncTargets {
        fun vnc(
            interventionId: String,
            sessionId: String,
            sessionGeneration: Long,
        ): SolverVncTarget?

        fun track(
            browser: String,
            connection: AutoCloseable,
        ): Boolean

        fun untrack(
            browser: String,
            connection: AutoCloseable,
        )
    }

    override fun available(
        interventionId: String,
        sessionId: String,
        sessionGeneration: Long,
    ): Boolean = socketTarget(interventionId, sessionId, sessionGeneration) != null

    override fun connect(
        interventionId: String,
        sessionId: String,
        sessionGeneration: Long,
        peer: BrowserPeer,
    ): BrowserPipe {
        val target = socketTarget(interventionId, sessionId, sessionGeneration) ?: throw BrowserAccessFailure("BROWSER_UNAVAILABLE")
        val channel =
            try {
                SocketChannel.open(StandardProtocolFamily.UNIX).also { it.connect(UnixDomainSocketAddress.of(target.socket)) }
            } catch (_: IOException) {
                throw BrowserAccessFailure("BROWSER_UNAVAILABLE")
            } catch (_: UnsupportedOperationException) {
                throw BrowserAccessFailure("BROWSER_UNAVAILABLE")
            }
        val relay = Relay(target.browser, channel, peer)
        if (!targets.track(target.browser, relay)) {
            relay.close()
            throw BrowserAccessFailure("BROWSER_UNAVAILABLE")
        }
        relay.start()
        return relay
    }

    private fun socketTarget(
        interventionId: String,
        sessionId: String,
        sessionGeneration: Long,
    ): SolverVncTarget? =
        targets.vnc(interventionId, sessionId, sessionGeneration)?.takeIf {
            safe(it.socket) && Files.exists(it.socket)
        }

    /** The socket is a plain entry of its directory, neither it nor its directory a link. */
    private fun safe(socket: Path): Boolean = !Files.isSymbolicLink(socket) && !Files.isSymbolicLink(socket.parent)

    private inner class Relay(
        private val browser: String,
        private val channel: SocketChannel,
        private val peer: BrowserPeer,
    ) : BrowserPipe {
        private val closed = AtomicBoolean()
        private val writeLock = Any()

        fun start() {
            Thread
                .ofPlatform()
                .daemon(true)
                .name("vnc-relay")
                .start(::read)
        }

        override fun send(bytes: ByteArray) {
            if (closed.get()) throw IOException("VNC relay closed")
            synchronized(writeLock) {
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { channel.close() }
            targets.untrack(browser, this)
            runCatching { peer.close() }
        }

        private fun read() {
            val buffer = ByteBuffer.allocate(READ_BYTES)
            try {
                while (!closed.get()) {
                    buffer.clear()
                    val count = channel.read(buffer)
                    if (count < 0) break
                    if (count > 0) peer.send(buffer.array().copyOf(count))
                }
            } catch (_: IOException) {
                // The socket closed: the display or the relay ended.
            } catch (failure: RuntimeException) {
                logger.debug("VNC relay ended error={}", failure.javaClass.simpleName)
            } finally {
                close()
            }
        }
    }

    private companion object {
        /** Below the desktop route's frame limit. */
        const val READ_BYTES = 64 * 1024
        val logger = LoggerFactory.getLogger(VncBrowserTransport::class.java)
    }
}
