package app.mangahappiness.application.services

import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.TrackerProvider
import app.mangahappiness.application.models.DueLibrarySync
import app.mangahappiness.application.models.StoredTrackerConnection
import app.mangahappiness.application.models.TrackerAccount
import app.mangahappiness.application.models.TrackerAuthKind
import app.mangahappiness.application.models.TrackerAuthorization
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.application.models.TrackerProviderInfo
import app.mangahappiness.application.models.TrackerTestResult
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.application.stores.TrackerAuthorizationStore
import app.mangahappiness.application.stores.TrackerConnectionStore
import app.mangahappiness.domain.models.tracker.TrackerConnection
import app.mangahappiness.domain.models.tracker.TrackerConnectionState
import app.mangahappiness.domain.models.tracker.TrackerLibrarySync
import app.mangahappiness.domain.models.tracker.TrackerRuleViolation
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import java.util.HexFormat

/**
 * The signed-in user's tracker connections. Every operation is owned by the authenticated user.
 * OAuth states are single use, bound to the session that started them, and expire; codes and
 * refresh tokens are exchanged here, so credentials never reach the browser. A credential the
 * provider refuses marks the connection expired. A user has at most one connection per tracker:
 * authenticating again the same external account keeps the connection (and its links), another
 * account replaces it.
 */
class TrackerService(
    providers: List<TrackerProvider>,
    private val connections: TrackerConnectionStore,
    private val authorizations: TrackerAuthorizationStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
    private val authorizationTtlMillis: Long = 10 * 60_000L,
) {
    private val providers = providers.associateBy { it.id }

    fun providers(): List<TrackerProviderInfo> = providers.values.map { TrackerProviderInfo(it.id, it.name, it.authKind, it.available) }

    fun connections(userId: String): List<TrackerConnection> = connections.connections(userId)

    /**
     * Starts an OAuth authorization from the application [base] the browser uses (its origin and the
     * deployment prefix, if any), under which the provider sends the browser back. Returns the
     * provider URL to open, once the provider did not refuse that return address.
     */
    fun authorize(
        userId: String,
        sessionHash: String,
        providerId: String,
        base: String,
        connectionId: String? = null,
    ): String {
        val provider = available(providerId)
        if (provider.authKind != TrackerAuthKind.OAUTH) throw TrackerRuleViolation(TrackerRuleViolation.UNKNOWN_PROVIDER)
        if (connectionId != null && connections.find(userId, connectionId)?.info?.provider != providerId) {
            throw TrackerRuleViolation(TrackerRuleViolation.CONNECTION_NOT_FOUND)
        }
        val redirectUri = "${validBase(base)}/trackers/callback/$providerId"
        provider.checkRedirect(redirectUri)
        val state = hex(32)
        val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(48))
        authorizations.save(
            TrackerAuthorization(
                state,
                userId,
                sessionHash,
                providerId,
                verifier,
                redirectUri,
                connectionId,
                now() + authorizationTtlMillis,
            ),
        )
        return provider.authorizationUrl(state, verifier, redirectUri)
    }

    /** Completes an authorization started by this same session; the state is consumed either way. */
    fun complete(
        userId: String,
        sessionHash: String,
        providerId: String,
        code: String,
        state: String,
    ): TrackerConnection {
        val authorization = authorizations.take(state)
        if (authorization == null || authorization.userId != userId || authorization.sessionHash != sessionHash ||
            authorization.provider != providerId || authorization.expiresAt <= now()
        ) {
            throw TrackerRuleViolation(TrackerRuleViolation.AUTHORIZATION_EXPIRED)
        }
        if (code.isBlank() || code.length > MAX_CODE) throw TrackerFailure(TrackerFailure.INVALID_CREDENTIALS)
        val provider = available(providerId)
        val issued = provider.exchange(code, authorization.verifier, authorization.redirectUri)
        val account = provider.account(issued)
        return keep(userId, provider, account, issued, authorization.connectionId)
    }

    /**
     * Connects a password provider: the [username] and [password] are exchanged once and never
     * stored. [connectionId] signs that connection in again.
     */
    fun signIn(
        userId: String,
        providerId: String,
        username: String,
        password: String,
        connectionId: String? = null,
    ): TrackerConnection {
        val provider = available(providerId)
        if (provider.authKind != TrackerAuthKind.PASSWORD) throw TrackerRuleViolation(TrackerRuleViolation.UNKNOWN_PROVIDER)
        if (connectionId != null && connections.find(userId, connectionId)?.info?.provider != providerId) {
            throw TrackerRuleViolation(TrackerRuleViolation.CONNECTION_NOT_FOUND)
        }
        val login = username.trim()
        if (login.isEmpty() || login.length > MAX_LOGIN || password.isEmpty() || password.length > MAX_LOGIN) {
            throw TrackerFailure(TrackerFailure.INVALID_CREDENTIALS)
        }
        val issued = provider.signIn(login, password)
        val account = provider.account(issued)
        return keep(userId, provider, account, issued, connectionId)
    }

    /** Checks the stored credential against the account it belongs to, refreshing it when needed. */
    fun test(
        userId: String,
        connectionId: String,
    ): TrackerTestResult {
        val stored = stored(userId, connectionId)
        return try {
            val account = withCredentials(stored) { provider, credential -> provider.account(credential) }
            TrackerTestResult(TrackerTestResult.VALID, account.name)
        } catch (failure: TrackerFailure) {
            when (failure.code) {
                TrackerFailure.AUTHENTICATION_REQUIRED, TrackerFailure.INVALID_CREDENTIALS -> TrackerTestResult(TrackerTestResult.INVALID)
                else -> TrackerTestResult(TrackerTestResult.UNAVAILABLE)
            }
        }
    }

    /** Saves the connection's triggers; a null [librarySync] keeps the current period. */
    fun updateTriggers(
        userId: String,
        connectionId: String,
        sendOnRead: Boolean,
        syncOnOpen: Boolean,
        librarySync: TrackerLibrarySync? = null,
    ): TrackerConnection {
        val current = stored(userId, connectionId).info
        return connections.updateTriggers(userId, connectionId, sendOnRead, syncOnOpen, librarySync ?: current.librarySync)
    }

    /** Connections whose periodic library synchronization is due at [at]. */
    fun dueLibrarySyncs(at: Long): List<DueLibrarySync> = connections.dueLibrarySyncs(at)

    fun markLibrarySynced(
        connectionId: String,
        at: Long,
    ) = connections.markLibrarySynced(connectionId, at)

    /** Removes the local connection, its credential and what depends on it; the external account is untouched. */
    fun disconnect(
        userId: String,
        connectionId: String,
    ) {
        if (!connections.delete(userId, connectionId)) throw TrackerRuleViolation(TrackerRuleViolation.CONNECTION_NOT_FOUND)
    }

    fun search(
        userId: String,
        connectionId: String,
        query: String,
    ): List<TrackerWork> {
        val text = query.trim()
        if (text.isEmpty() || text.length > MAX_QUERY) throw TrackerRuleViolation(TrackerRuleViolation.INVALID_QUERY)
        return withCredentials(stored(userId, connectionId)) { provider, credential -> provider.search(credential, text) }
    }

    /**
     * Runs [block] with the connection's credential: an expiring credential is refreshed first and
     * a refused one is refreshed once and retried. A credential that cannot be renewed marks the
     * connection expired and fails with [TrackerFailure.AUTHENTICATION_REQUIRED].
     */
    fun <T> withCredentials(
        stored: StoredTrackerConnection,
        block: (TrackerProvider, TrackerCredentials) -> T,
    ): T {
        val provider = providers[stored.info.provider] ?: throw TrackerRuleViolation(TrackerRuleViolation.UNKNOWN_PROVIDER)
        var credential = stored.credentials
        if (credential.expiresAt != null && credential.expiresAt <= now() + REFRESH_MARGIN_MILLIS) {
            credential = renew(stored, provider, credential)
        }
        return try {
            block(provider, credential)
        } catch (failure: TrackerFailure) {
            if (failure.code != TrackerFailure.AUTHENTICATION_REQUIRED || credential.refreshToken == null) {
                if (failure.code == TrackerFailure.AUTHENTICATION_REQUIRED) throw expired(stored)
                throw failure
            }
            val renewed = renew(stored, provider, credential)
            try {
                block(provider, renewed)
            } catch (again: TrackerFailure) {
                if (again.code == TrackerFailure.AUTHENTICATION_REQUIRED) throw expired(stored)
                throw again
            }
        }
    }

    fun stored(
        userId: String,
        connectionId: String,
    ): StoredTrackerConnection =
        connections.find(userId, connectionId) ?: throw TrackerRuleViolation(TrackerRuleViolation.CONNECTION_NOT_FOUND)

    private fun renew(
        stored: StoredTrackerConnection,
        provider: TrackerProvider,
        credential: TrackerCredentials,
    ): TrackerCredentials {
        if (credential.refreshToken == null) throw expired(stored)
        val renewed =
            try {
                provider.refresh(credential)
            } catch (failure: TrackerFailure) {
                if (failure.code == TrackerFailure.AUTHENTICATION_REQUIRED || failure.code == TrackerFailure.INVALID_CREDENTIALS) {
                    throw expired(stored)
                }
                throw failure
            }
        connections.saveCredentials(stored.info.id, renewed)
        return renewed
    }

    private fun expired(stored: StoredTrackerConnection): TrackerFailure {
        connections.markState(stored.info.id, TrackerConnectionState.EXPIRED)
        return TrackerFailure(TrackerFailure.AUTHENTICATION_REQUIRED)
    }

    /**
     * Asks the provider which external account an imported credential belongs to, refreshing it
     * first when it carries a refresh token and is expired. Fails with [TrackerFailure] when the
     * provider refuses it (expired, revoked or issued for another client).
     */
    fun identifyImported(
        providerId: String,
        credentials: TrackerCredentials,
    ): Pair<TrackerAccount, TrackerCredentials> {
        val provider = available(providerId)
        val usable =
            if (credentials.expiresAt != null && credentials.expiresAt <= now() + REFRESH_MARGIN_MILLIS &&
                credentials.refreshToken != null
            ) {
                provider.refresh(credentials)
            } else {
                credentials
            }
        return provider.account(usable) to usable
    }

    /**
     * Saves an imported credential the user confirmed. A connection to another account of the same
     * provider is kept and nothing is saved (null); the same account is renewed; otherwise a new
     * connection is created.
     */
    fun adoptImported(
        userId: String,
        providerId: String,
        account: TrackerAccount,
        credentials: TrackerCredentials,
    ): TrackerConnection? {
        val provider = available(providerId)
        val existing = connections.connections(userId).firstOrNull { it.provider == provider.id }
        if (existing != null && existing.accountId != account.id) return null
        return keep(userId, provider, account, credentials, existing?.id)
    }

    /**
     * Keeps the new credential on the right connection. The connection being renewed, or else the
     * user's connection to the same tracker (and server), is kept when the account is the same and
     * replaced, with everything that depends on it, when it is another account; without one, a new
     * connection is created.
     */
    private fun keep(
        userId: String,
        provider: TrackerProvider,
        account: TrackerAccount,
        issued: TrackerCredentials,
        renewing: String?,
    ): TrackerConnection {
        val previous =
            renewing?.let { connections.find(userId, it) }
                ?: connections
                    .connections(userId)
                    .firstOrNull { it.provider == provider.id }
                    ?.let { connections.find(userId, it.id) }
        val same = previous?.takeIf { it.info.accountId == account.id }
        val sameAccount = same ?: connections.byAccount(userId, provider.id, account.id)
        if (previous != null && same == null) connections.delete(userId, previous.info.id)
        return if (sameAccount != null) {
            connections.renew(userId, sameAccount.info.id, account, issued)
        } else {
            connections.create(userId, provider.id, account, issued)
        }
    }

    private fun available(providerId: String): TrackerProvider {
        val provider = providers[providerId] ?: throw TrackerRuleViolation(TrackerRuleViolation.UNKNOWN_PROVIDER)
        if (!provider.available) throw TrackerRuleViolation(TrackerRuleViolation.PROVIDER_UNAVAILABLE)
        return provider
    }

    /** An http(s) origin, optionally followed by a path prefix of plain segments without a trailing slash. */
    private fun validBase(base: String): String {
        val uri = runCatching { URI(base) }.getOrNull()
        val path = uri?.rawPath.orEmpty()
        if (uri == null || uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.userInfo != null ||
            !(path.isEmpty() || (BASE_PATH.matches(path) && path.split('/').none { it == "." || it == ".." })) || uri.rawQuery != null ||
            uri.rawFragment != null
        ) {
            throw TrackerRuleViolation(TrackerRuleViolation.INVALID_CONNECTION)
        }
        return "${uri.scheme}://${uri.rawAuthority}".lowercase() + path
    }

    private fun bytes(count: Int) = ByteArray(count).also(random::nextBytes)

    private fun hex(count: Int) = HexFormat.of().formatHex(bytes(count))

    private companion object {
        const val MAX_QUERY = 200
        const val MAX_CODE = 4096
        const val MAX_LOGIN = 256
        const val REFRESH_MARGIN_MILLIS = 60_000L

        /** A deployment prefix: plain segments, a leading slash and no trailing one. */
        val BASE_PATH = Regex("""(?:/[A-Za-z0-9._~-]+)+""")
    }
}
