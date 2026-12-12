package app.mangahappiness.server.routes.sources

import app.mangahappiness.domain.models.source.ChallengeSolverSettings
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.payloads.ChallengeSolverSettingsView
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/** Durable limit of simultaneous automatic challenge resolutions shared by every source. */
fun Route.challengeSolverRoutes() {
    val solver = application.components.sources.challengeSolver
    get("/api/settings/challenge-solver") {
        call.respondJson(ChallengeSolverSettingsView.of(call.blocking { solver.settings() }))
    }
    put("/api/settings/challenge-solver") {
        val request = call.receiveJson<ChallengeSolverSettingsRequest>()
        val settings = ChallengeSolverSettings(requireNotNull(request.maxConcurrent))
        call.respondJson(ChallengeSolverSettingsView.of(call.blocking { solver.save(settings) }))
    }
}

@Serializable
private data class ChallengeSolverSettingsRequest(
    val maxConcurrent: Int? = null,
)
