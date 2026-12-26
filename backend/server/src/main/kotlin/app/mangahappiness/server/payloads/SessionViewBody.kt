package app.mangahappiness.server.payloads

import app.mangahappiness.application.models.BrowserAccess
import app.mangahappiness.application.models.ChapterView
import app.mangahappiness.application.models.DetailsView
import app.mangahappiness.application.models.InitialCookie
import app.mangahappiness.application.models.InterventionView
import app.mangahappiness.application.models.JobView
import app.mangahappiness.application.models.LibraryPage
import app.mangahappiness.application.models.ManagementSnapshot
import app.mangahappiness.application.models.MangaView
import app.mangahappiness.application.models.ReplacedChapterView
import app.mangahappiness.application.models.SearchView
import app.mangahappiness.application.models.SessionView
import app.mangahappiness.application.models.SourceIdentity
import app.mangahappiness.domain.models.catalog.CatalogCacheSettings
import app.mangahappiness.domain.models.catalog.CatalogPart
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.source.Choice
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceFilter
import app.mangahappiness.domain.models.source.SourcePreference
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.server.http.ApiJson
import app.mangahappiness.server.http.JSON
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.queryBoolean
import app.mangahappiness.server.http.queryEnum
import app.mangahappiness.server.http.queryInt
import app.mangahappiness.server.http.queryList
import app.mangahappiness.server.http.rawHeader
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondCover
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import io.ktor.http.HttpHeaders
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Serializable
data class SessionViewBody(
    val id: String,
    val sourceId: String,
    val generation: Long,
    val revision: Long,
    val sourceRevision: String?,
    val ownUserAgent: Boolean,
    /** `SHARED`, `OWN` or `SOLVER`; null for a runner that does not tell it. */
    val userAgentOrigin: String?,
    /** The solver that delivers the source's pages now, because its site refuses the server. */
    val pageDelivery: SolverPageDeliveryBody?,
) {
    companion object {
        fun of(value: SessionView) =
            SessionViewBody(
                value.id,
                value.sourceId,
                value.generation,
                value.revision,
                value.sourceRevision,
                value.ownUserAgent,
                value.userAgentOrigin?.name,
                value.pageDelivery?.let { SolverPageDeliveryBody(it.solver, it.until) },
            )
    }
}
