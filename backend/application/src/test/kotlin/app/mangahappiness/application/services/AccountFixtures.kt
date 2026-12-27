package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.PasswordHasher
import app.mangahappiness.application.models.IssuedSession
import app.mangahappiness.application.models.LanguagePreference
import app.mangahappiness.application.models.SecondFactorState
import app.mangahappiness.application.models.SessionClient
import app.mangahappiness.application.models.SignInResult
import app.mangahappiness.application.models.UserCredentials
import app.mangahappiness.application.models.UserSession
import app.mangahappiness.application.models.UserUpdate
import app.mangahappiness.application.stores.KnownDeviceStore
import app.mangahappiness.application.stores.LanguagePreferenceStore
import app.mangahappiness.application.stores.SecondFactorStore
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

    /** Accounts whose known devices an update forgot, for [MemoryDevices] to drop. */
    val forgotten = mutableListOf<String>()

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
        if (update.forgetDevices) forgotten += id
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
        publicId: String,
        userId: String,
        now: Long,
        expiresAt: Long,
        absoluteExpiresAt: Long,
        userAgent: String?,
        clientAddress: String?,
    ) {
        sessions[tokenHash] =
            UserSession(tokenHash, publicId, rows.getValue(userId).user, now, now, expiresAt, absoluteExpiresAt, userAgent, clientAddress)
    }

    override fun session(tokenHash: String) = sessions[tokenHash]

    override fun touch(
        tokenHash: String,
        lastUsedAt: Long,
        expiresAt: Long,
        clientAddress: String?,
    ) {
        sessions[tokenHash]?.let {
            sessions[tokenHash] =
                UserSession(
                    tokenHash,
                    it.publicId,
                    it.user,
                    it.createdAt,
                    lastUsedAt,
                    expiresAt,
                    it.absoluteExpiresAt,
                    it.userAgent,
                    clientAddress ?: it.clientAddress,
                )
        }
    }

    override fun close(tokenHash: String) {
        sessions.remove(tokenHash)
    }

    override fun sessions(userId: String) = sessions.values.filter { it.user.id == userId }.sortedByDescending { it.lastUsedAt }

    override fun closeOwned(
        userId: String,
        publicId: String,
    ) = sessions.entries.removeIf { it.value.user.id == userId && it.value.publicId == publicId }

    override fun closeOthers(
        userId: String,
        keep: String,
    ) {
        sessions.entries.removeIf { it.value.user.id == userId && it.key != keep }
    }

    override fun purgeExpired(now: Long) {
        sessions.entries.removeIf { it.value.expiresAt <= now || it.value.absoluteExpiresAt <= now }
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
        sessions.replaceAll { _, s ->
            if (s.user.id == id) {
                UserSession(
                    s.tokenHash,
                    s.publicId,
                    user,
                    s.createdAt,
                    s.lastUsedAt,
                    s.expiresAt,
                    s.absoluteExpiresAt,
                    s.userAgent,
                    s.clientAddress,
                )
            } else {
                s
            }
        }
    }
}

/** In-memory known devices with the store's contract. */
internal class MemoryDevices(
    private val accounts: MemoryAccounts,
) : KnownDeviceStore {
    val seen = linkedMapOf<Pair<String, String>, Long>()

    override fun known(
        deviceHash: String,
        userId: String,
        since: Long,
    ): Boolean {
        accounts.forgotten.forEach(::forget)
        accounts.forgotten.clear()
        return (seen[deviceHash to userId] ?: return false) >= since
    }

    override fun remember(
        deviceHash: String,
        userId: String,
        now: Long,
        limit: Int,
    ) {
        seen[deviceHash to userId] = now
        val surplus =
            seen
                .filterKeys { it.second == userId }
                .entries
                .sortedByDescending { it.value }
                .drop(limit)
        surplus.forEach { seen.remove(it.key) }
    }

    override fun forget(userId: String) {
        seen.keys.removeIf { it.second == userId }
    }
}

/** In-memory second factors with the store's contract. */
internal class MemorySecondFactors(
    private val accounts: MemoryAccounts,
) : SecondFactorStore {
    private class Row(
        val secret: ByteArray,
        val startedAt: Long,
        var confirmedAt: Long? = null,
        var lastStep: Long? = null,
        val codes: MutableMap<String, Long?> = linkedMapOf(),
    )

    private val rows = linkedMapOf<String, Row>()

    override fun secondFactor(userId: String) =
        rows[userId]?.let { SecondFactorState(it.secret, it.startedAt, it.confirmedAt, it.lastStep) }

    override fun activeUsers() = rows.filterValues { it.confirmedAt != null }.keys

    override fun startSetup(
        userId: String,
        secret: ByteArray,
        now: Long,
    ): Boolean {
        if (rows[userId]?.confirmedAt != null) return false
        rows[userId] = Row(secret, now)
        return true
    }

    override fun confirm(
        userId: String,
        startedAt: Long,
        step: Long,
        now: Long,
        recoveryCodeHashes: List<String>,
    ): Boolean {
        val row = rows[userId]?.takeIf { it.confirmedAt == null && it.startedAt == startedAt } ?: return false
        row.confirmedAt = now
        row.lastStep = step
        replaceRecoveryCodes(userId, recoveryCodeHashes)
        return true
    }

    override fun acceptStep(
        userId: String,
        step: Long,
    ): Boolean {
        val row = rows[userId]?.takeIf { it.confirmedAt != null } ?: return false
        if (row.lastStep != null && step <= checkNotNull(row.lastStep)) return false
        row.lastStep = step
        return true
    }

    override fun useRecoveryCode(
        userId: String,
        codeHash: String,
        now: Long,
    ): Boolean {
        val row = rows[userId]?.takeIf { it.confirmedAt != null } ?: return false
        if (!row.codes.containsKey(codeHash) || row.codes[codeHash] != null) return false
        row.codes[codeHash] = now
        return true
    }

    override fun unusedRecoveryCodes(userId: String) = rows[userId]?.codes?.values?.count { it == null } ?: 0

    override fun replaceRecoveryCodes(
        userId: String,
        codeHashes: List<String>,
    ) {
        val row = rows[userId] ?: return
        row.codes.clear()
        codeHashes.forEach { row.codes[it] = null }
    }

    override fun remove(
        userId: String,
        revokeAccess: Boolean,
    ) {
        rows.remove(userId)
        if (revokeAccess) {
            accounts.sessions.entries.removeIf { it.value.user.id == userId }
            accounts.forgotten += userId
        }
    }
}

/** Signs in with a client address only and expects a session, as tests without a second factor do. */
internal fun AuthenticationService.login(
    username: String,
    password: String,
    client: String,
): IssuedSession = (login(username, password, SessionClient(client)) as SignInResult.SignedIn).session

internal class AccountsFixture {
    val clock = ManualClock()
    val accounts = MemoryAccounts()
    val hasher = PlainHasher()
    val throttle = LoginThrottle(clock)
    val devices = MemoryDevices(accounts)
    val secondFactorStore = MemorySecondFactors(accounts)
    val secondFactor = SecondFactorService(accounts, secondFactorStore, accounts, hasher, "manga.example.org", clock)
    val authentication = AuthenticationService(accounts, accounts, hasher, throttle, devices, secondFactor, clock)
    val sessionManagement = SessionManagementService(accounts, clock)
    private var next = 0
    private val ids = { "00000000-0000-0000-0000-%012d".format(++next) }
    val setup = SetupService(accounts, hasher, authentication, clock, ids)
    val management = UserManagementService(accounts, hasher, clock, ids)
    val account = AccountService(accounts, hasher, LanguageSettings(accounts), clock)
}
