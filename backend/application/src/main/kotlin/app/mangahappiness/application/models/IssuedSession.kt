package app.mangahappiness.application.models

import app.mangahappiness.domain.models.user.User

/**
 * A session just opened; [token] is sent only in the session cookie and never logged. [deviceToken]
 * marks the browser as a known device of the account and travels only in its own cookie;
 * [recoveryCodesLeft] is set when the sign-in used a recovery code.
 */
class IssuedSession(
    val token: String,
    val user: User,
    val expiresAt: Long,
    val deviceToken: String? = null,
    val recoveryCodesLeft: Int? = null,
) {
    override fun toString(): String = "IssuedSession(${user.id}, redacted)"
}
