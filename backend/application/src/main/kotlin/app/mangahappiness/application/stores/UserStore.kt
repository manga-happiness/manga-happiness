package app.mangahappiness.application.stores

import app.mangahappiness.application.models.UserCredentials
import app.mangahappiness.application.models.UserUpdate
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.Username

/**
 * Durable users. Changes run in short write transactions that see every user, so rules over the
 * whole set (such as keeping an enabled administrator) cannot race with another change.
 */
interface UserStore {
    fun hasUsers(): Boolean

    /** Stores [user] only while no user exists, counting and inserting atomically; false otherwise. */
    fun createFirst(
        user: User,
        passwordHash: String,
    ): Boolean

    /** Stores a new user; fails with `USERNAME_TAKEN` when the username exists in any casing. */
    fun create(
        user: User,
        passwordHash: String,
    )

    fun user(id: String): User?

    fun users(): List<User>

    fun credentials(username: Username): UserCredentials?

    fun passwordHash(id: String): String?

    /**
     * Applies the update [change] computes from the target and every user; fails with
     * `USER_NOT_FOUND` when [id] does not exist. Exceptions from [change] leave everything unchanged.
     */
    fun update(
        id: String,
        change: (target: User, users: List<User>) -> UserUpdate,
    ): User

    /** Removes the user and its sessions after [check] accepts it; fails with `USER_NOT_FOUND`. */
    fun remove(
        id: String,
        check: (target: User, users: List<User>) -> Unit,
    )
}
