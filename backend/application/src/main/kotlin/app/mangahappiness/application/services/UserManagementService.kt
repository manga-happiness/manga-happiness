package app.mangahappiness.application.services

import app.mangahappiness.application.PasswordHasher
import app.mangahappiness.application.models.UserUpdate
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.user.PasswordPolicy
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.domain.services.UserAdministrationBusinessService
import java.util.UUID

/**
 * Administrator use cases over users. Usernames are unique without case, an enabled administrator
 * always remains, and disabling, resetting the password or removing a user ends its sessions.
 * Disabling also deletes the user's reading API keys, so re-enabling requires issuing new ones;
 * removing the user removes them as well.
 */
class UserManagementService(
    private val users: UserStore,
    private val hasher: PasswordHasher,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ids: () -> String = { UUID.randomUUID().toString() },
    /** Runs after a user was removed, with the user ID. */
    private val removed: (String) -> Unit = {},
) {
    fun list(): List<User> = users.users()

    fun create(
        username: String,
        password: String,
        role: String,
    ): User {
        val name = Username.parse(username)
        val parsedRole = UserRole.fromWire(role)
        PasswordPolicy.validate(password)
        val hash = hasher.hash(password)
        val now = clock()
        return User(ids(), name, parsedRole, false, now, now, now).also { users.create(it, hash) }
    }

    fun changeRole(
        id: String,
        role: String,
    ): User {
        val parsedRole = UserRole.fromWire(role)
        return users.update(id) { target, all ->
            val after = target.copy(role = parsedRole, updatedAt = clock())
            UserAdministrationBusinessService.requireActiveAdministrator(all, id, after)
            UserUpdate(after)
        }
    }

    /** Disables or re-enables a user; disabling ends every session and deletes every reading API key of that user. */
    fun setDisabled(
        id: String,
        disabled: Boolean,
    ): User =
        users.update(id) { target, all ->
            val after = target.copy(disabled = disabled, updatedAt = clock())
            UserAdministrationBusinessService.requireActiveAdministrator(all, id, after)
            UserUpdate(after, revokeSessions = disabled, removeReadingKeys = disabled)
        }

    /**
     * Replaces a user's password and ends its sessions. When administrators reset their own
     * password, the session they act from ([actorSession], a token hash) continues.
     */
    fun resetPassword(
        id: String,
        password: String,
        actorId: String? = null,
        actorSession: String? = null,
    ): User {
        PasswordPolicy.validate(password)
        val hash = hasher.hash(password)
        return users.update(id) { target, _ ->
            val now = clock()
            UserUpdate(
                target.copy(updatedAt = now, passwordChangedAt = now),
                passwordHash = hash,
                revokeSessions = true,
                keepSession = actorSession.takeIf { actorId == id },
                forgetDevices = true,
            )
        }
    }

    fun remove(id: String) {
        users.remove(id) { _, all -> UserAdministrationBusinessService.requireActiveAdministrator(all, id, null) }
        runCatching { removed(id) }
    }
}
