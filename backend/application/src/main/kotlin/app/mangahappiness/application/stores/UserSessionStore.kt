package app.mangahappiness.application.stores

import app.mangahappiness.application.models.UserSession

/** Server-side sessions keyed by the SHA-256 hash of their token; tokens themselves are never stored. */
interface UserSessionStore {
    fun open(
        tokenHash: String,
        publicId: String,
        userId: String,
        now: Long,
        expiresAt: Long,
        absoluteExpiresAt: Long,
        userAgent: String?,
        clientAddress: String?,
    )

    fun session(tokenHash: String): UserSession?

    fun touch(
        tokenHash: String,
        lastUsedAt: Long,
        expiresAt: Long,
        clientAddress: String?,
    )

    fun close(tokenHash: String)

    /** The sessions of [userId], most recently used first. */
    fun sessions(userId: String): List<UserSession>

    /** Ends the session [publicId] of [userId]; false when [userId] has no such session. */
    fun closeOwned(
        userId: String,
        publicId: String,
    ): Boolean

    /** Ends every session of [userId] except the one whose token hash is [keep]. */
    fun closeOthers(
        userId: String,
        keep: String,
    )

    fun purgeExpired(now: Long)
}
