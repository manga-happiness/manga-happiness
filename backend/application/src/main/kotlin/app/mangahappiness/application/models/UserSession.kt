package app.mangahappiness.application.models

import app.mangahappiness.domain.models.user.User

/**
 * A stored session with the user it belongs to, read again on every request. [publicId] is the only
 * identifier shown to its owner; [userAgent] and [clientAddress] are what the browser reported and
 * where it connected from, for the list of active sessions.
 */
class UserSession(
    val tokenHash: String,
    val publicId: String,
    val user: User,
    val createdAt: Long,
    val lastUsedAt: Long,
    val expiresAt: Long,
    val absoluteExpiresAt: Long,
    val userAgent: String?,
    val clientAddress: String?,
) {
    override fun toString(): String = "UserSession(${user.id}, expiresAt=$expiresAt)"
}
