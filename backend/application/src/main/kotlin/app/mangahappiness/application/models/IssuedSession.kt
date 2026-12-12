package app.mangahappiness.application.models

import app.mangahappiness.domain.models.user.User

/** A session just opened; [token] is sent only in the session cookie and never logged. */
class IssuedSession(
    val token: String,
    val user: User,
    val expiresAt: Long,
) {
    override fun toString(): String = "IssuedSession(${user.id}, redacted)"
}
