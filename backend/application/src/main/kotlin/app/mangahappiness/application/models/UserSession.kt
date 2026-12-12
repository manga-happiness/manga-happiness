package app.mangahappiness.application.models

import app.mangahappiness.domain.models.user.User

/** A stored session with the user it belongs to, read again on every request. */
class UserSession(
    val tokenHash: String,
    val user: User,
    val createdAt: Long,
    val lastUsedAt: Long,
    val expiresAt: Long,
) {
    override fun toString(): String = "UserSession(${user.id}, expiresAt=$expiresAt)"
}
