package app.mangahappiness.server.routes.sources

import app.mangahappiness.application.models.RuntimeCompatibility
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.respondFresh
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import kotlinx.serialization.Serializable

/** Whether the source runner matches this application; the interface blocks itself when it does not. */
fun Route.runtimeCompatibilityRoutes() {
    val compatibility = application.components.sources.runtimeCompatibility
    get("/api/runtime/compatibility") {
        call.respondFresh(RuntimeCompatibilityView.of(call.blocking { compatibility.compatibility() }))
    }
}

@Serializable
private data class RuntimeCompatibilityView(
    val state: String,
    val code: String?,
) {
    companion object {
        fun of(value: RuntimeCompatibility) = RuntimeCompatibilityView(value.state.name, value.code)
    }
}
