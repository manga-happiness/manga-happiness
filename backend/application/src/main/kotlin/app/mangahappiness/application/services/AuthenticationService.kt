package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.PasswordHasher
import app.mangahappiness.application.models.AuthenticatedSession
import app.mangahappiness.application.models.IssuedSession
import app.mangahappiness.application.models.SessionClient
import app.mangahappiness.application.models.SignInResult
import app.mangahappiness.application.models.UserCredentials
import app.mangahappiness.application.stores.KnownDeviceStore
import app.mangahappiness.application.stores.UserSessionStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRuleViolation
import app.mangahappiness.domain.models.user.Username
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat
import java.util.Locale
import java.util.UUID

/**
 * Sign-in, sign-out and session resolution. A session token is 256 random bits; only its SHA-256
 * hash is stored. Sessions expire after [SESSION_LIFETIME_MS] without use, are extended at most once
 * per [RENEW_INTERVAL_MS] (which bounds writes to SQLite) and end [ABSOLUTE_LIFETIME_MS] after they
 * started whatever their use. Every resolution reads the user again, so role changes and disabling
 * apply to the next request.
 *
 * Failed sign-ins count against the account, or instead against the known device they come from,
 * and against the client address ([LoginThrottle]); a browser where the account completed a sign-in
 * stays known for [DEVICE_LIFETIME_MS] after its last one. With a second factor, a correct password
 * opens a code step of [CHALLENGE_LIFETIME_MS] and at most [CHALLENGE_ATTEMPTS] wrong codes before
 * any session exists.
 */
class AuthenticationService(
    private val users: UserStore,
    private val sessions: UserSessionStore,
    private val hasher: PasswordHasher,
    private val throttle: LoginThrottle,
    private val devices: KnownDeviceStore,
    private val secondFactors: SecondFactorService,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val gate: PasswordCheckGate = PasswordCheckGate(),
    /** Told the account when a right password is followed by wrong codes; never given a code. */
    private val secondFactorFailed: (String) -> Unit = {},
) {
    /** Compared against when the username is unknown, so both outcomes cost one hash check. */
    private val absentUserHash by lazy { hasher.hash(newToken()) }

    private class PendingSignIn(
        val userId: String,
        val deviceHash: String?,
        val knownDevice: Boolean,
        val expiresAt: Long,
        var failures: Int = 0,
    )

    private val pending = HashMap<String, PendingSignIn>()

    /**
     * Checks credentials. Unknown usernames, wrong passwords and disabled users all fail with the same
     * `INVALID_CREDENTIALS`; refused attempts fail with `TOO_MANY_ATTEMPTS`. A correct password opens
     * a session, or the code step when the account has a second factor.
     */
    fun login(
        username: String,
        password: String,
        client: SessionClient,
    ): SignInResult {
        val name = username.trim().lowercase(Locale.ROOT)
        val credentials =
            try {
                users.credentials(Username.parse(username))
            } catch (_: UserRuleViolation) {
                null
            }
        val deviceHash = deviceHash(client)
        val known = known(deviceHash, credentials)
        val account =
            if (known) {
                LoginThrottle.deviceKey(
                    checkNotNull(deviceHash),
                    checkNotNull(credentials).user.id,
                )
            } else {
                LoginThrottle.accountKey(name)
            }
        val attempt = throttle.begin(listOf(account, LoginThrottle.clientKey(client.address)))
        val matches =
            try {
                gate.check(known) { hasher.matches(password, credentials?.passwordHash ?: absentUserHash) }
            } catch (failure: Throwable) {
                attempt.abandoned()
                throw failure
            }
        if (credentials == null || !matches || credentials.user.disabled) {
            attempt.failed()
            throw AccountFailure(AccountFailure.INVALID_CREDENTIALS)
        }
        attempt.succeeded()
        val user = credentials.user
        if (!secondFactors.active(user.id)) return SignInResult.SignedIn(signedIn(user, client, deviceHash))
        val token = newToken()
        val expiresAt = clock() + CHALLENGE_LIFETIME_MS
        synchronized(pending) {
            val now = clock()
            pending.entries.removeIf { it.value.expiresAt <= now }
            if (pending.size >= MAX_PENDING) pending.remove(pending.minBy { it.value.expiresAt }.key)
            pending[hash(token)] = PendingSignIn(user.id, deviceHash, known, expiresAt)
        }
        return SignInResult.SecondFactorRequired(token, expiresAt)
    }

    /**
     * Completes the code step of [challengeToken] with a [code] of the app or a [recoveryCode]. A
     * missing or expired step fails with `INVALID_CREDENTIALS`, so the password is asked again; a wrong
     * code with `INVALID_SECOND_FACTOR`, and the step ends after [CHALLENGE_ATTEMPTS] of them.
     */
    fun completeSecondFactor(
        challengeToken: String?,
        code: String?,
        recoveryCode: String?,
        client: SessionClient,
    ): IssuedSession {
        val key = challengeToken?.takeIf(TOKEN_FORMAT::matches)?.let(::hash) ?: throw AccountFailure(AccountFailure.INVALID_CREDENTIALS)
        val step =
            synchronized(pending) { pending[key]?.takeIf { it.expiresAt > clock() } }
                ?: throw AccountFailure(AccountFailure.INVALID_CREDENTIALS).also { synchronized(pending) { pending.remove(key) } }
        val user = users.user(step.userId)?.takeIf { !it.disabled } ?: throw AccountFailure(AccountFailure.INVALID_CREDENTIALS)
        val account =
            if (step.knownDevice) {
                LoginThrottle.secondFactorDeviceKey(checkNotNull(step.deviceHash), user.id)
            } else {
                LoginThrottle.secondFactorAccountKey(user.id)
            }
        val attempt = throttle.begin(listOf(account, LoginThrottle.clientKey(client.address)))
        val verified =
            try {
                secondFactors.verify(user.id, code?.takeIf(String::isNotBlank), recoveryCode?.takeIf(String::isNotBlank))
            } catch (failure: Throwable) {
                attempt.abandoned()
                throw failure
            }
        if (!verified) {
            attempt.failed()
            val exhausted =
                synchronized(pending) {
                    step.failures += 1
                    (step.failures >= CHALLENGE_ATTEMPTS).also { if (it) pending.remove(key) }
                }
            secondFactorFailed(user.username.value)
            throw AccountFailure(if (exhausted) AccountFailure.INVALID_CREDENTIALS else AccountFailure.INVALID_SECOND_FACTOR)
        }
        attempt.succeeded()
        synchronized(pending) { pending.remove(key) }
        val left = if (code.isNullOrBlank()) secondFactors.unusedRecoveryCodes(user.id) else null
        return signedIn(user, client, step.deviceHash, left)
    }

    /** Opens a new session for [user] after every factor; expired sessions of anyone are purged on the way. */
    fun open(
        user: User,
        client: SessionClient,
    ): IssuedSession = signedIn(user, client, deviceHash(client))

    /** The session of [token] with its current user, or null when unknown, expired or disabled. */
    fun resolve(
        token: String?,
        clientAddress: String? = null,
    ): AuthenticatedSession? {
        if (token == null || !TOKEN_FORMAT.matches(token)) return null
        val tokenHash = hash(token)
        val session = sessions.session(tokenHash) ?: return null
        val now = clock()
        if (session.expiresAt <= now || session.absoluteExpiresAt <= now) {
            sessions.close(tokenHash)
            return null
        }
        if (session.user.disabled) return null
        if (now - session.lastUsedAt < RENEW_INTERVAL_MS) return AuthenticatedSession(session.user, tokenHash, session.expiresAt, false)
        val expiresAt = minOf(now + SESSION_LIFETIME_MS, session.absoluteExpiresAt)
        sessions.touch(tokenHash, now, expiresAt, clientAddress?.take(MAX_ADDRESS))
        return AuthenticatedSession(session.user, tokenHash, expiresAt, true)
    }

    /** The current user of a session already resolved, or null once it ended or the user was disabled. */
    fun current(tokenHash: String): User? {
        val session = sessions.session(tokenHash) ?: return null
        val now = clock()
        return session.user.takeIf { session.expiresAt > now && session.absoluteExpiresAt > now && !it.disabled }
    }

    fun logout(token: String?) {
        if (token != null && TOKEN_FORMAT.matches(token)) sessions.close(hash(token))
    }

    private fun signedIn(
        user: User,
        client: SessionClient,
        deviceHash: String?,
        recoveryCodesLeft: Int? = null,
    ): IssuedSession {
        val token = newToken()
        val now = clock()
        val expiresAt = now + SESSION_LIFETIME_MS
        sessions.purgeExpired(now)
        sessions.open(
            hash(token),
            UUID.randomUUID().toString(),
            user.id,
            now,
            expiresAt,
            now + ABSOLUTE_LIFETIME_MS,
            client.userAgent?.let(::userAgent),
            client.address.take(MAX_ADDRESS),
        )
        // The browser keeps its device token; one without a valid token gets a new one.
        val deviceToken = client.deviceToken?.takeIf { deviceHash != null } ?: newToken()
        devices.remember(hash(deviceToken), user.id, now, DEVICE_LIMIT)
        return IssuedSession(token, user, expiresAt, deviceToken, recoveryCodesLeft)
    }

    private fun deviceHash(client: SessionClient): String? = client.deviceToken?.takeIf(TOKEN_FORMAT::matches)?.let(::hash)

    private fun known(
        deviceHash: String?,
        credentials: UserCredentials?,
    ): Boolean = deviceHash != null && credentials != null && devices.known(deviceHash, credentials.user.id, clock() - DEVICE_LIFETIME_MS)

    private fun newToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

    companion object {
        const val SESSION_LIFETIME_MS = 30L * 24 * 60 * 60 * 1000
        const val ABSOLUTE_LIFETIME_MS = 90L * 24 * 60 * 60 * 1000
        const val RENEW_INTERVAL_MS = 60L * 60 * 1000
        const val DEVICE_LIFETIME_MS = 400L * 24 * 60 * 60 * 1000
        const val DEVICE_LIMIT = 20
        const val CHALLENGE_LIFETIME_MS = 5L * 60 * 1000
        const val CHALLENGE_ATTEMPTS = 5
        private const val MAX_PENDING = 1_000
        private const val MAX_USER_AGENT = 256
        private const val MAX_ADDRESS = 45
        private val TOKEN_FORMAT = Regex("[A-Za-z0-9_-]{43}")

        fun hash(token: String): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()))

        /** The User-Agent as shown in the session list: control characters removed, at most [MAX_USER_AGENT] characters. */
        fun userAgent(value: String): String? =
            value
                .filterNot(Char::isISOControl)
                .trim()
                .take(MAX_USER_AGENT)
                .takeIf(String::isNotEmpty)
    }
}
