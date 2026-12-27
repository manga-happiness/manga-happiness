package app.mangahappiness.server.composition

import app.mangahappiness.server.events.DESKTOP_FRAME_LIMIT
import app.mangahappiness.server.events.LibraryEvents
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.BasePathGate
import app.mangahappiness.server.http.ComponentsKey
import app.mangahappiness.server.http.SecurityHeaders
import app.mangahappiness.server.routes.applicationRoutes
import app.mangahappiness.server.security.RequestAuthentication
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets

/**
 * The Ktor application: [components] for the routes, the security headers of every answer, error
 * mapping, the deployment prefix gate, authentication before routing, library change tracking and
 * WebSockets, then every route, mounted under the deployment prefix when there is one.
 */
fun Application.module(components: ApplicationComponents) {
    attributes.put(ComponentsKey, components)
    install(SecurityHeaders)
    install(StatusPages) { with(ApiErrors) { install() } }
    install(BasePathGate)
    install(RequestAuthentication.plugin)
    install(LibraryEvents.plugin)
    install(WebSockets) {
        maxFrameSize = DESKTOP_FRAME_LIMIT
    }
    val prefix = components.basePath.prefix
    routing {
        if (prefix.isEmpty()) applicationRoutes() else route(prefix) { applicationRoutes() }
    }
}
