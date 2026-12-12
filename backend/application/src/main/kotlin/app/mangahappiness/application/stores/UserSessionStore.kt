package app.mangahappiness.application.stores

import app.mangahappiness.application.models.UserSession

/** Server-side sessions keyed by the SHA-256 hash of their token; tokens themselves are never stored. */
interface UserSessionStore {
    fun open(
        tokenHash: String,
        userId: String,
        now: Long,
        expiresAt: Long,
    )

    fun session(tokenHash: String): UserSession?

    fun touch(
        tokenHash: String,
        lastUsedAt: Long,
        expiresAt: Long,
    )

    fun close(tokenHash: String)

    fun purgeExpired(now: Long)
}
