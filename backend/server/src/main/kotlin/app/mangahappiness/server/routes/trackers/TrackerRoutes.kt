package app.mangahappiness.server.routes.trackers

import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.models.TrackerProviderInfo
import app.mangahappiness.application.models.TrackerTestResult
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.domain.models.tracker.TrackerConnection
import app.mangahappiness.domain.models.tracker.TrackerLibrarySync
import app.mangahappiness.domain.models.tracker.TrackerRuleViolation
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.ApiJson
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.InvalidRequest
import app.mangahappiness.server.http.JSON
import app.mangahappiness.server.http.UnsupportedMediaType
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.receiveOptionalJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import app.mangahappiness.server.payloads.TrackerConnectionView
import app.mangahappiness.server.payloads.TrackerTestView
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveText
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

/**
 * The signed-in user's tracker connections, open to every role and limited to the caller's own
 * connections. OAuth starts here and finishes from the application page the provider returns to,
 * a same-site request that carries the session cookie; password providers sign in here once.
 * Never cached.
 */
fun Route.trackerRoutes() {
    val trackers = application.components.trackers.service
    route("/api/me/trackers") {
        get {
            val user = call.session().user.id
            val view =
                call.blocking {
                    TrackersView(
                        trackers.providers().map(TrackerProviderView::of),
                        trackers.connections(user).map(TrackerConnectionView::of),
                    )
                }
            call.respondFresh(view)
        }
        post("/{provider}/authorize") {
            val provider = call.pathParameter("provider")
            val body = call.receiveOptionalJson(AuthorizeRequest.serializer())
            val session = call.session()
            val base = call.trackerBase()
            val url = call.blocking { trackers.authorize(session.user.id, session.tokenHash, provider, base, body?.connectionId) }
            call.respondFresh(AuthorizationView(url))
        }
        post("/{provider}/sign-in") {
            val provider = call.pathParameter("provider")
            val body = call.receiveJson<SignInRequest>()
            val user = call.session().user.id
            val connection = call.blocking { trackers.signIn(user, provider, body.username, body.password, body.connectionId) }
            call.respondFresh(TrackerConnectionView.of(connection))
        }
        post("/oauth/complete") {
            val body = call.receiveJson<OAuthCompletion>()
            val session = call.session()
            val connection = call.blocking { trackers.complete(session.user.id, session.tokenHash, body.provider, body.code, body.state) }
            call.respondFresh(TrackerConnectionView.of(connection))
        }
        post("/connections/{id}/test") {
            val id = call.pathParameter("id")
            val user = call.session().user.id
            call.respondFresh(TrackerTestView.of(call.blocking { trackers.test(user, id) }))
        }
        put("/connections/{id}") {
            val id = call.pathParameter("id")
            val body = call.receiveJson<TriggerRequest>()
            val user = call.session().user.id
            val connection =
                call.blocking {
                    trackers.updateTriggers(user, id, body.sendOnRead, body.syncOnOpen, body.librarySync?.let(TrackerLibrarySync::fromWire))
                }
            call.respondFresh(TrackerConnectionView.of(connection))
        }
        delete("/connections/{id}") {
            val id = call.pathParameter("id")
            val user = call.session().user.id
            call.blocking { trackers.disconnect(user, id) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
        post("/connections/{id}/search") {
            val id = call.pathParameter("id")
            val body = call.receiveJson<TrackerSearchRequest>()
            val user = call.session().user.id
            call.respondFresh(call.blocking { trackers.search(user, id, body.query) }.map(TrackerWorkView::of))
        }
    }
}

fun StatusPagesConfig.trackerErrors() {
    exception<TrackerRuleViolation> { call, error ->
        val status =
            when (error.code) {
                in TRACKER_NOT_FOUND -> HttpStatusCode.NotFound
                in TRACKER_CONFLICT -> HttpStatusCode.Conflict
                else -> HttpStatusCode.BadRequest
            }
        call.respondJson(TrackerErrorView.serializer(), TrackerErrorView(error.code), status, CacheControls.NO_STORE)
    }
    // Provider failures never answer 401, which belongs to the application session.
    exception<TrackerFailure> { call, error ->
        val status =
            when (error.code) {
                TrackerFailure.AUTHENTICATION_REQUIRED -> HttpStatusCode.Conflict
                in TRACKER_REFUSED -> HttpStatusCode.UnprocessableEntity
                TrackerFailure.RATE_LIMITED -> HttpStatusCode.TooManyRequests
                else -> HttpStatusCode.BadGateway
            }
        if (status.value >= 500) ApiErrors.logServerFailure(call, status, error.code)
        error.retryAfterSeconds?.let { call.response.headers.append(HttpHeaders.RetryAfter, it.toString()) }
        call.respondJson(
            TrackerErrorView.serializer(),
            TrackerErrorView(error.code, error.retryAfterSeconds, error.redirectUri),
            status,
            CacheControls.NO_STORE,
        )
    }
}

/**
 * The application base the browser uses: its origin, already checked against this application for
 * unsafe requests, followed by the deployment prefix.
 */
private fun ApplicationCall.trackerBase(): String =
    (request.headers[HttpHeaders.Origin] ?: "${request.local.scheme}://${request.headers[HttpHeaders.Host] ?: request.local.serverHost}") +
        components.basePath.prefix

private val TRACKER_NOT_FOUND =
    setOf(TrackerRuleViolation.CONNECTION_NOT_FOUND, TrackerRuleViolation.UNKNOWN_PROVIDER, TrackerRuleViolation.LINK_NOT_FOUND)
private val TRACKER_REFUSED = setOf(TrackerFailure.INVALID_CREDENTIALS, TrackerFailure.REJECTED, TrackerFailure.REDIRECT_REFUSED)
private val TRACKER_CONFLICT =
    setOf(
        TrackerRuleViolation.AUTHORIZATION_EXPIRED,
        TrackerRuleViolation.PROVIDER_UNAVAILABLE,
        TrackerRuleViolation.NOT_IN_LIBRARY,
    )

@Serializable
private data class TrackerProviderView(
    val id: String,
    val name: String,
    val auth: String,
    val available: Boolean,
) {
    companion object {
        fun of(value: TrackerProviderInfo) = TrackerProviderView(value.id, value.name, value.authKind.wire, value.available)
    }
}

@Serializable
private data class TrackersView(
    val providers: List<TrackerProviderView>,
    val connections: List<TrackerConnectionView>,
)

@Serializable
private data class AuthorizeRequest(
    val connectionId: String? = null,
)

/** A password provider's sign-in; the password is used once and never shown in logs or text. */
@Serializable
private data class SignInRequest(
    val username: String,
    val password: String,
    val connectionId: String? = null,
) {
    override fun toString(): String = "SignInRequest(connectionId=$connectionId)"
}

@Serializable
private data class AuthorizationView(
    val authorizationUrl: String,
)

@Serializable
private data class OAuthCompletion(
    val provider: String,
    val code: String,
    val state: String,
)

@Serializable
private data class TriggerRequest(
    val sendOnRead: Boolean,
    val syncOnOpen: Boolean,
    /** Absent keeps the current period. */
    val librarySync: String? = null,
)

@Serializable
private data class TrackerSearchRequest(
    val query: String,
)

/** One search result of a provider, as [TrackerWork] is written. */
@Serializable
private data class TrackerWorkView(
    val remoteId: String,
    val title: String,
    val alternativeTitles: List<String>,
    val format: String?,
    val year: Int?,
    val chapters: Int?,
    val volumes: Int?,
    val coverUrl: String?,
    val url: String?,
) {
    companion object {
        fun of(value: TrackerWork) =
            TrackerWorkView(
                value.remoteId,
                value.title,
                value.alternativeTitles,
                value.format,
                value.year,
                value.chapters,
                value.volumes,
                value.coverUrl,
                value.url,
            )
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class TrackerErrorView(
    val code: String,
    val retryAfterSeconds: Long? = null,
    /** The address to register at the service, present only when it refused this server's. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val redirectUri: String? = null,
)
