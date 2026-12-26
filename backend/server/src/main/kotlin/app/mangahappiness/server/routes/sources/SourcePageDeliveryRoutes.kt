package app.mangahappiness.server.routes.sources

import app.mangahappiness.application.models.SourcePageDeliveryView
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

/** Whether a challenge solver may deliver the pages of a source when its site refuses the server. */
internal fun Route.sourcePageDeliveryRoutes() {
    val delivery = application.components.sources.pageDelivery
    route("/api/sources/{sourceId}/page-delivery") {
        get {
            val sourceId = call.pathParameter("sourceId")
            call.respondFresh(SourcePageDeliveryBody.of(call.blocking { delivery.view(sourceId) }))
        }
        put {
            val sourceId = call.pathParameter("sourceId")
            val allowed = call.receiveJson<SourcePageDeliveryRequest>().allowed
            call.respondFresh(SourcePageDeliveryBody.of(call.blocking { delivery.save(sourceId, allowed) }))
        }
    }
}

@Serializable
private data class SourcePageDeliveryRequest(
    val allowed: Boolean,
)

@Serializable
private data class SourcePageDeliveryBody(
    val allowed: Boolean,
    /** Whether the active runner can do it; null while it is stopped. */
    val supported: Boolean?,
) {
    companion object {
        fun of(view: SourcePageDeliveryView) = SourcePageDeliveryBody(view.allowed, view.supported)
    }
}
