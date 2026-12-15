package app.mangahappiness.application.services

import app.mangahappiness.application.BrowserAccessFailure
import app.mangahappiness.application.BrowserPeer
import app.mangahappiness.application.BrowserPipe
import app.mangahappiness.application.BrowserTransport
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.BrowserAccess
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Single-use, short-lived tickets bind the user action to one live intervention/generation. */
class BrowserAccessService(
    private val sources: SourceService,
    private val runtime: SourceRuntime,
    private val transport: BrowserTransport,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Ticket(
        val interventionId: String,
        val sessionId: String,
        val generation: Long,
        val expiresAt: Long,
    )

    private val tickets = mutableMapOf<String, Ticket>()
    private val random = SecureRandom()

    @Synchronized
    fun issue(interventionId: String): BrowserAccess {
        tickets.entries.removeIf { it.value.expiresAt <= now() }
        if (tickets.size >= 64) throw BrowserAccessFailure("BROWSER_CAPACITY_EXCEEDED")
        val state = sources.refreshState()
        val intervention =
            state.interventions.firstOrNull {
                it.id == interventionId && it.browserAvailable &&
                    it.state in setOf("WAITING_FOR_HUMAN", "VALIDATING")
            } ?: throw BrowserAccessFailure("INTERVENTION_EXPIRED")
        val session = state.sessions.firstOrNull { it.id == intervention.sessionId } ?: throw BrowserAccessFailure("INTERVENTION_EXPIRED")
        if (!transport.available(interventionId, session.id, session.generation)) throw BrowserAccessFailure("BROWSER_UNAVAILABLE")
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(36).also(random::nextBytes))
        val expiry = now() + 30_000
        tickets[hash(token)] = Ticket(interventionId, session.id, session.generation, expiry)
        return BrowserAccess("/interventions/$interventionId/browser?ticket=$token", expiry)
    }

    fun connect(
        interventionId: String,
        token: String,
        peer: BrowserPeer,
    ): BrowserPipe {
        val ticket = synchronized(this) { tickets.remove(hash(token)) } ?: throw BrowserAccessFailure("INTERVENTION_EXPIRED")
        if (ticket.interventionId != interventionId || ticket.expiresAt <= now()) throw BrowserAccessFailure("INTERVENTION_EXPIRED")
        val state = runtime.state()
        if (state.interventions.none {
                it.id == interventionId && it.sessionId == ticket.sessionId && it.browserAvailable &&
                    it.state in setOf("WAITING_FOR_HUMAN", "VALIDATING")
            } ||
            state.sessions.none { it.id == ticket.sessionId && it.generation == ticket.generation }
        ) {
            throw BrowserAccessFailure("INTERVENTION_EXPIRED")
        }
        return transport.connect(interventionId, ticket.sessionId, ticket.generation, peer)
    }

    private fun hash(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") {
            "%02x".format(it)
        }
}
