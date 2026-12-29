package app.mangahappiness.application

import app.mangahappiness.application.models.TrackerAccount
import app.mangahappiness.application.models.TrackerAuthKind
import app.mangahappiness.application.models.TrackerClient
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.application.models.TrackerProgress
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.domain.models.tracker.TrackerEntry
import app.mangahappiness.domain.models.tracker.TrackerListStatus

/**
 * One tracking service, implemented by an infrastructure adapter and registered by its stable [id].
 * Every call names the credential it uses; adapters keep no account state, never log credentials
 * and answer failures as [TrackerFailure].
 */
interface TrackerProvider {
    val id: String
    val name: String
    val authKind: TrackerAuthKind

    /** False when the deployment did not configure what the provider needs (an OAuth client). */
    val available: Boolean

    /** True when administrators must register an OAuth client for this provider. */
    val requiresClient: Boolean get() = false

    /** Checks a registered client with the provider, without any user account. */
    fun testClient(client: TrackerClient): Unit = throw TrackerFailure(TrackerFailure.REJECTED)

    /** OAuth providers: where the browser authorizes; [verifier] is the PKCE verifier kept server-side. */
    fun authorizationUrl(
        state: String,
        verifier: String,
        redirectUri: String,
    ): String = throw TrackerFailure(TrackerFailure.REJECTED)

    /**
     * OAuth providers: fails with [TrackerFailure.REDIRECT_REFUSED] when the service is known to
     * refuse the registered client with [redirectUri], before the browser leaves for a page that
     * cannot come back. Anything else, an unreachable service included, lets the browser go.
     */
    fun checkRedirect(redirectUri: String) = Unit

    /** OAuth providers: exchanges the authorization code on the server. */
    fun exchange(
        code: String,
        verifier: String,
        redirectUri: String,
    ): TrackerCredentials = throw TrackerFailure(TrackerFailure.REJECTED)

    /**
     * Password providers: exchanges the account's [username] and [password] once for a credential;
     * neither is kept. [TrackerFailure.INVALID_CREDENTIALS] when the service refuses them.
     */
    fun signIn(
        username: String,
        password: String,
    ): TrackerCredentials = throw TrackerFailure(TrackerFailure.REJECTED)

    /** A new credential from a refresh token; [TrackerFailure.AUTHENTICATION_REQUIRED] when it is refused. */
    fun refresh(credentials: TrackerCredentials): TrackerCredentials = throw TrackerFailure(TrackerFailure.AUTHENTICATION_REQUIRED)

    /** The external account the credential belongs to; also the connection test. */
    fun account(credentials: TrackerCredentials): TrackerAccount

    fun search(
        credentials: TrackerCredentials,
        query: String,
    ): List<TrackerWork>

    /** The account's aggregated progress on one remote work, or null when it is not in the account's list. */
    fun progress(
        credentials: TrackerCredentials,
        remoteId: String,
    ): TrackerProgress?

    /** The work in the account's list with everything the user can edit, or null when it is not in the list. */
    fun entry(
        credentials: TrackerCredentials,
        remoteId: String,
    ): TrackerEntry? = progress(credentials, remoteId)?.let { TrackerEntry(TrackerListStatus.READING, it.chaptersRead) }

    /** Saves a manual edit of the work in the account's list, adding it when missing, and answers what was stored. */
    fun saveEntry(
        credentials: TrackerCredentials,
        remoteId: String,
        entry: TrackerEntry,
    ): TrackerEntry = throw TrackerFailure(TrackerFailure.REJECTED)

    /** Raises the account's progress on one remote work to [chaptersRead], adding the work when it is missing. */
    fun updateProgress(
        credentials: TrackerCredentials,
        remoteId: String,
        chaptersRead: Int,
    ): TrackerProgress
}
