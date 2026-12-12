package app.mangahappiness.application.models

import app.mangahappiness.domain.models.user.User

/**
 * The session behind the current request, with the user's current role and state. [renewed] is
 * true when this request extended the expiry, so the cookie lifetime is extended as well.
 */
class AuthenticatedSession(
    val user: User,
    val tokenHash: String,
    val expiresAt: Long,
    val renewed: Boolean,
) {
    override fun toString(): String = "AuthenticatedSession(${user.id}, ${user.role})"
}
