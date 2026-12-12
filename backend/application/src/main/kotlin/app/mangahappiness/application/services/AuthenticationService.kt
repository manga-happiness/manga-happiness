package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.PasswordHasher
import app.mangahappiness.application.models.AuthenticatedSession
import app.mangahappiness.application.models.IssuedSession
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

/**
 * Sign-in, sign-out and session resolution. A session token is 256 random bits; only its SHA-256
 * hash is stored. Sessions expire after [SESSION_LIFETIME_MS] without use and are extended at most
 * once per [RENEW_INTERVAL_MS], which bounds writes to SQLite. Every resolution reads the user
 * again, so role changes and disabling apply to the next request.
 */
class AuthenticationService(
    private val users: UserStore,
    private val sessions: UserSessionStore,
    private val hasher: PasswordHasher,
    private val throttle: LoginThrottle,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    /** Compared against when the username is unknown, so both outcomes cost one hash check. */
    private val absentUserHash by lazy { hasher.hash(newToken()) }

    /**
     * Opens a session for valid credentials. Unknown usernames, wrong passwords and disabled users
     * all fail with the same `INVALID_CREDENTIALS`; throttled keys fail with `TOO_MANY_ATTEMPTS`.
     */
    fun login(
        username: String,
        password: String,
        client: String,
    ): IssuedSession {
        val key = username.trim().lowercase(Locale.ROOT)
        throttle.check(key, client)
        val credentials =
            try {
                users.credentials(Username.parse(username))
            } catch (_: UserRuleViolation) {
                null
            }
        val matches = hasher.matches(password, credentials?.passwordHash ?: absentUserHash)
        if (credentials == null || !matches || credentials.user.disabled) {
            throttle.failed(key, client)
            throw AccountFailure(AccountFailure.INVALID_CREDENTIALS)
        }
        throttle.succeeded(key, client)
        return open(credentials.user)
    }

    /** Opens a new session for [user]; expired sessions of anyone are purged on the way. */
    fun open(user: User): IssuedSession {
        val token = newToken()
        val now = clock()
        val expiresAt = now + SESSION_LIFETIME_MS
        sessions.purgeExpired(now)
        sessions.open(hash(token), user.id, now, expiresAt)
        return IssuedSession(token, user, expiresAt)
    }

    /** The session of [token] with its current user, or null when unknown, expired or disabled. */
    fun resolve(token: String?): AuthenticatedSession? {
        if (token == null || !TOKEN_FORMAT.matches(token)) return null
        val tokenHash = hash(token)
        val session = sessions.session(tokenHash) ?: return null
        val now = clock()
        if (session.expiresAt <= now) {
            sessions.close(tokenHash)
            return null
        }
        if (session.user.disabled) return null
        if (now - session.lastUsedAt < RENEW_INTERVAL_MS) return AuthenticatedSession(session.user, tokenHash, session.expiresAt, false)
        val expiresAt = now + SESSION_LIFETIME_MS
        sessions.touch(tokenHash, now, expiresAt)
        return AuthenticatedSession(session.user, tokenHash, expiresAt, true)
    }

    /** The current user of a session already resolved, or null once it ended or the user was disabled. */
    fun current(tokenHash: String): User? {
        val session = sessions.session(tokenHash) ?: return null
        return session.user.takeIf { session.expiresAt > clock() && !it.disabled }
    }

    fun logout(token: String?) {
        if (token != null && TOKEN_FORMAT.matches(token)) sessions.close(hash(token))
    }

    private fun newToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

    companion object {
        const val SESSION_LIFETIME_MS = 30L * 24 * 60 * 60 * 1000
        const val RENEW_INTERVAL_MS = 60L * 60 * 1000
        private val TOKEN_FORMAT = Regex("[A-Za-z0-9_-]{43}")

        fun hash(token: String): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.toByteArray()))
    }
}
