package app.mangahappiness.server.events

import app.mangahappiness.application.BrowserPeer
import app.mangahappiness.application.BrowserPipe
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.session
import app.mangahappiness.server.security.RequestAuthentication
import app.mangahappiness.server.security.RoutePolicy
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * The intervention desktop, relayed to the runner with binary frames. The handshake requires a
 * curator or administrator session ([RequestAuthentication] refuses it before the upgrade) and the
 * short-lived ticket issued for the intervention; neither grants the desktop alone.
 */
fun Route.desktopRoutes() {
    val components = application.components
    desktopRelay(components.blocking) { id, ticket, peer -> components.sources.browserAccess.connect(id, ticket, peer) }
}

/**
 * The relay of [desktopRoutes], with the connection to the runner given by [connect] (which checks
 * the ticket); it runs on [blocking]. A bad path or ticket, or a refused connection, closes the
 * socket with a policy violation.
 */
internal fun Route.desktopRelay(
    blocking: CoroutineDispatcher,
    connect: (interventionId: String, ticket: String, peer: BrowserPeer) -> BrowserPipe,
) {
    webSocket(RoutePolicy.DESKTOP_PATH) {
        val id = call.parameters["id"]?.takeIf(INTERVENTION_ID::matches)
        val query =
            call.request.local.uri
                .substringAfter('?', "")
        val ticket = TICKET.matchEntire(query)?.groupValues?.get(1)
        if (id == null || ticket == null) return@webSocket close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, ""))
        val socket = this
        val peer =
            object : BrowserPeer {
                override fun send(bytes: ByteArray) {
                    runBlocking { socket.outgoing.send(Frame.Binary(true, bytes)) }
                }

                override fun close() {
                    socket.launch { runCatching { socket.close(CloseReason(CloseReason.Codes.NORMAL, "")) } }
                }
            }
        val pipe: BrowserPipe =
            try {
                withContext(blocking) { connect(id, ticket, peer) }
            } catch (_: Exception) {
                return@webSocket close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, ""))
            }
        try {
            for (frame in incoming) {
                if (frame !is Frame.Binary) continue
                val bytes = frame.readBytes()
                try {
                    withContext(blocking) { pipe.send(bytes) }
                } catch (_: ClosedSendChannelException) {
                    break
                } catch (_: Exception) {
                    close(CloseReason(CloseReason.Codes.INTERNAL_ERROR, ""))
                    break
                }
            }
        } finally {
            runCatching { pipe.close() }
        }
    }
}

private val INTERVENTION_ID = Regex("[A-Za-z0-9_.:-]{1,128}")
private val TICKET = Regex("ticket=([A-Za-z0-9_-]{48})")

/** Largest binary frame of the intervention desktop relay. */
const val DESKTOP_FRAME_LIMIT = 256L * 1024
