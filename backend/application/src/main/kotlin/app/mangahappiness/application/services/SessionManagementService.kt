package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.models.UserSession
import app.mangahappiness.application.stores.UserSessionStore

/**
 * What every user sees and ends of their own sessions. A session is named by its public id, never
 * its token or hash, and one of another account is answered as if it did not exist.
 */
class SessionManagementService(
    private val sessions: UserSessionStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** The live sessions of [userId], most recently used first. */
    fun sessions(userId: String): List<UserSession> {
        val now = clock()
        return sessions.sessions(userId).filter { it.expiresAt > now && it.absoluteExpiresAt > now }
    }

    /** Ends the session [publicId] of [userId]; `SESSION_NOT_FOUND` when the account has no such session. */
    fun end(
        userId: String,
        publicId: String,
    ) {
        if (!sessions.closeOwned(userId, publicId)) throw AccountFailure(AccountFailure.SESSION_NOT_FOUND)
    }

    /** Ends every session of [userId] except [currentSession] (a token hash). */
    fun endOthers(
        userId: String,
        currentSession: String,
    ) = sessions.closeOthers(userId, currentSession)
}
