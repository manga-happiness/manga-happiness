package app.mangahappiness.application.models

import app.mangahappiness.domain.models.user.User

/** A user with its stored password hash, only for verifying a sign-in. */
class UserCredentials(
    val user: User,
    val passwordHash: String,
) {
    override fun toString(): String = "UserCredentials(${user.id}, redacted)"
}
