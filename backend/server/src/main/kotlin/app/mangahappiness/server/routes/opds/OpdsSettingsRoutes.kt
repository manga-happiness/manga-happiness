package app.mangahappiness.server.routes.opds

import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.payloads.OpdsSettingsBody
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/**
 * "Permitir OPDS" on the "Geral" tab of "Configurações do servidor" (administrators), and whether the
 * catalog is served, for the "Chaves de API" tab of every signed-in user.
 */
internal fun Route.opdsSettingsRoutes() {
    val settings = application.components.opds.settings

    get("/api/settings/opds") { call.respondFresh(OpdsSettingsBody(call.blocking { settings.allowed() })) }
    put("/api/settings/opds") {
        val allowed = call.receiveJson<OpdsSettingsBody>().allowed
        call.respondFresh(OpdsSettingsBody(call.blocking { settings.save(allowed) }))
    }
    get("/api/me/opds-status") { call.respondFresh(OpdsStatusBody(call.blocking { settings.allowed() })) }
}

@Serializable
private data class OpdsStatusBody(
    val opdsAllowed: Boolean,
)
