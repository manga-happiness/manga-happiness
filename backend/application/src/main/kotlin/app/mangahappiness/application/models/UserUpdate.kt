package app.mangahappiness.application.models

import app.mangahappiness.domain.models.user.User

/**
 * The replacement of a stored user. A new [passwordHash] replaces the password; [revokeSessions]
 * ends every session of the user except the one whose token hash is [keepSession];
 * [removeReadingKeys] deletes every reading API key of the user and [forgetDevices] every known
 * device of the user in the same transaction.
 */
class UserUpdate(
    val user: User,
    val passwordHash: String? = null,
    val revokeSessions: Boolean = false,
    val keepSession: String? = null,
    val removeReadingKeys: Boolean = false,
    val forgetDevices: Boolean = false,
) {
    override fun toString(): String = "UserUpdate(${user.id}, revokeSessions=$revokeSessions)"
}
