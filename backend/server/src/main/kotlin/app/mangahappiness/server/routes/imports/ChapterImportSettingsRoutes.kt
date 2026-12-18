package app.mangahappiness.server.routes.imports

import app.mangahappiness.application.ChapterImportFailure
import app.mangahappiness.domain.models.imports.ImportSettings
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.payloads.ImportSettingsRequest
import app.mangahappiness.server.payloads.ImportSettingsView
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

/**
 * Upload limits of the chapter import, configured by administrators on "Configurações do servidor".
 * Its failures answer `400` ([chapterImportErrors]).
 */
fun Route.chapterImportSettingsRoutes() {
    val imports = application.components.imports.service
    route("/api/settings/imports") {
        get { call.respondFresh(ImportSettingsView.of(call.blocking { imports.importSettings() })) }
        put {
            val request = call.receiveJson<ImportSettingsRequest>()
            val saved =
                call.blocking {
                    imports.saveImportSettings(
                        request.maxFileBytes ?: throw ChapterImportFailure(ChapterImportFailure.INVALID_SETTINGS),
                        request.maxSessionBytes ?: throw ChapterImportFailure(ChapterImportFailure.INVALID_SETTINGS),
                        request.maxFiles ?: throw ChapterImportFailure(ChapterImportFailure.INVALID_SETTINGS),
                        request.maxPendingBytes,
                    )
                }
            call.respondFresh(ImportSettingsView.of(saved))
        }
    }
}
