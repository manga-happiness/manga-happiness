package app.mangahappiness.server.routes.sources

import app.mangahappiness.application.services.RepositoryRefreshCoordinator
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshRun
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshSettings
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.payloads.RepositoryRefreshRunView
import app.mangahappiness.server.payloads.RepositoryRefreshSettingsBody
import app.mangahappiness.server.payloads.RepositoryRefreshesView
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable

/** The scheduled refresh of every repository index on the automation tab, for administrators. */
fun Route.repositoryRefreshRoutes() {
    val refreshes = application.components.sources.repositoryRefreshes
    get("/api/automation/repositories") {
        call.respondFresh(call.blocking { refreshesView(refreshes) })
    }
    put("/api/automation/repositories/settings") {
        val body = call.receiveJson<RepositoryRefreshSettingsBody>()
        call.respondFresh(
            call.blocking {
                refreshes.saveSettings(RepositoryRefreshSettings(body.intervalHours))
                refreshesView(refreshes)
            },
        )
    }
    // Starts a refresh now; it runs in the background and the tab reads its progress.
    post("/api/automation/repositories/run") {
        call.respondJson(RepositoryRefreshRunView.of(call.blocking { refreshes.startManual() }), HttpStatusCode.Accepted)
    }
}

internal fun refreshesView(refreshes: RepositoryRefreshCoordinator) =
    RepositoryRefreshesView(
        refreshes.settings().intervalHours,
        refreshes.nextScheduledAt(),
        refreshes.running()?.let(RepositoryRefreshRunView::of),
        refreshes.latest()?.let(RepositoryRefreshRunView::of),
    )
