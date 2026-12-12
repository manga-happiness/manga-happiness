package app.mangahappiness.server.routes.trackers

import app.mangahappiness.application.models.TrackerClientInfo
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.receiveOptionalJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.payloads.TrackerClientView
import app.mangahappiness.server.payloads.TrackerTestView
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import java.net.URI

/**
 * OAuth clients of the tracking services, administrators only. This is the only endpoint that
 * returns client ids; client secrets are never returned. Never cached.
 */
fun Route.trackerClientRoutes() {
    val components = application.components
    val clients = components.trackers.clients

    // The scheme and authority followed by the deployment prefix, under which the callback route lives.
    val publicBase =
        runCatching { URI(components.publicUrl) }
            .getOrNull()
            ?.takeIf { it.scheme in setOf("http", "https") && !it.rawAuthority.isNullOrBlank() && it.userInfo == null }
            ?.let { "${it.scheme}://${it.rawAuthority}".lowercase() + components.basePath.prefix }

    route("/api/settings/trackers") {
        get {
            call.respondFresh(TrackerClientsView(publicBase, call.blocking { clients.clients() }.map(TrackerClientView::of)))
        }
        put("/{provider}") {
            val provider = call.pathParameter("provider")
            val body = call.receiveJson<TrackerClientRequest>()
            val saved = call.blocking { clients.save(provider, body.clientId, body.clientSecret, body.keepSecret) }
            call.respondFresh(TrackerClientView.of(saved))
        }
        delete("/{provider}") {
            val provider = call.pathParameter("provider")
            call.blocking { clients.delete(provider) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
        // Tests the typed values before saving them; without a body, the saved client.
        post("/{provider}/test") {
            val provider = call.pathParameter("provider")
            val body = call.receiveOptionalJson(TrackerClientTest.serializer())
            call.respondFresh(TrackerTestView.of(call.blocking { clients.test(provider, body?.clientId, body?.clientSecret) }))
        }
    }
}

/**
 * The clients and the public base this server is configured with (the origin of `manga.public-url`
 * and the deployment prefix), from which the interface lists the redirect URLs to register next to
 * the address in use.
 */
@Serializable
private data class TrackerClientsView(
    val publicUrl: String?,
    val clients: List<TrackerClientView>,
)

/** Values to test before saving; an omitted secret uses the saved one. */
@Serializable
private data class TrackerClientTest(
    val clientId: String? = null,
    val clientSecret: String? = null,
)

/** A null [clientSecret] with [keepSecret] keeps the saved secret; otherwise it is replaced or cleared. */
@Serializable
private data class TrackerClientRequest(
    val clientId: String,
    val clientSecret: String? = null,
    val keepSecret: Boolean = true,
)
