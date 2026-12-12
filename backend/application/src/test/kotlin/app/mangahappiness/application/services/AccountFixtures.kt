package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.PasswordHasher
import app.mangahappiness.application.models.LanguagePreference
import app.mangahappiness.application.models.UserCredentials
import app.mangahappiness.application.models.UserSession
import app.mangahappiness.application.models.UserUpdate
import app.mangahappiness.application.stores.LanguagePreferenceStore
import app.mangahappiness.application.stores.UserSessionStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.Username

/** Reversible stand-in for BCrypt, so service tests stay fast; tests only compare outcomes. */
internal class PlainHasher : PasswordHasher {
    override fun hash(password: String) = "hashed:$password"

    override fun matches(
        password: String,
        hash: String,
    ) = hash == "hashed:$password"
}

internal class ManualClock(
    var now: Long = 1_000_000,
) : () -> Long {
    override fun invoke() = now

    fun advance(millis: Long) {
        now += millis
    }
}

/** In-memory users and sessions with the same contract as the JPA adapter. */
internal class MemoryAccounts :
    UserStore,
    UserSessionStore,
    LanguagePreferenceStore {
    private class Row(
        var user: User,
        var hash: String,
        var language: String = "auto",
    )

    private val rows = linkedMapOf<String, Row>()
    val sessions = linkedMapOf<String, UserSession>()

    override fun hasUsers() = rows.isNotEmpty()

    @Synchronized
    override fun createFirst(
        user: User,
        passwordHash: String,
    ): Boolean {
        if (rows.isNotEmpty()) return false
        rows[user.id] = Row(user, passwordHash)
        return true
    }

    @Synchronized
    override fun create(
        user: User,
        passwordHash: String,
    ) {
        if (rows.values.any { it.user.username == user.username }) throw AccountFailure(AccountFailure.USERNAME_TAKEN)
        rows[user.id] = Row(user, passwordHash)
    }

    override fun user(id: String) = rows[id]?.user

    override fun users() = rows.values.map { it.user }

    override fun credentials(username: Username) =
        rows.values
            .firstOrNull {
                it.user.username == username
            }?.let { UserCredentials(it.user, it.hash) }

    override fun passwordHash(id: String) = rows[id]?.hash

    @Synchronized
    override fun update(
        id: String,
        change: (target: User, users: List<User>) -> UserUpdate,
    ): User {
        val row = rows[id] ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)
        val update = change(row.user, users())
        row.user = update.user
        update.passwordHash?.let { row.hash = it }
        if (update.revokeSessions) sessions.entries.removeIf { it.value.user.id == id && it.key != update.keepSession }
        refreshSessions(id)
        return update.user
    }

    @Synchronized
    override fun remove(
        id: String,
        check: (target: User, users: List<User>) -> Unit,
    ) {
        val row = rows[id] ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)
        check(row.user, users())
        rows.remove(id)
        sessions.entries.removeIf { it.value.user.id == id }
    }

    override fun open(
        tokenHash: String,
        userId: String,
        now: Long,
        expiresAt: Long,
    ) {
        sessions[tokenHash] = UserSession(tokenHash, rows.getValue(userId).user, now, now, expiresAt)
    }

    override fun session(tokenHash: String) = sessions[tokenHash]

    override fun touch(
        tokenHash: String,
        lastUsedAt: Long,
        expiresAt: Long,
    ) {
        sessions[tokenHash]?.let { sessions[tokenHash] = UserSession(tokenHash, it.user, it.createdAt, lastUsedAt, expiresAt) }
    }

    override fun close(tokenHash: String) {
        sessions.remove(tokenHash)
    }

    override fun purgeExpired(now: Long) {
        sessions.entries.removeIf { it.value.expiresAt <= now }
    }

    override fun language(userId: String) =
        LanguagePreference(rows[userId]?.language ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND))

    override fun saveLanguage(
        userId: String,
        preference: LanguagePreference,
    ) {
        (rows[userId] ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)).language = preference.language
    }

    /** Sessions read the user again, like the adapter's join on every lookup. */
    private fun refreshSessions(id: String) {
        val user = rows[id]?.user ?: return
        sessions.replaceAll { _, s -> if (s.user.id == id) UserSession(s.tokenHash, user, s.createdAt, s.lastUsedAt, s.expiresAt) else s }
    }
}

internal class AccountsFixture {
    val clock = ManualClock()
    val accounts = MemoryAccounts()
    val hasher = PlainHasher()
    val throttle = LoginThrottle(clock)
    val authentication = AuthenticationService(accounts, accounts, hasher, throttle, clock)
    private var next = 0
    private val ids = { "00000000-0000-0000-0000-%012d".format(++next) }
    val setup = SetupService(accounts, hasher, authentication, clock, ids)
    val management = UserManagementService(accounts, hasher, clock, ids)
    val account = AccountService(accounts, hasher, LanguageSettings(accounts), clock)
}
