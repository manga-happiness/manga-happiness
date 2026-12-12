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
import app.mangahappiness.application.models.PageView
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
data class JobViewBody(
    val id: String,
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val mangaTitle: String,
    val chapterName: String,
    val status: String,
    val completedPages: Int,
    val sourcePageCount: Int,
    val outputFileCount: Int,
    val errorCode: String?,
    val warning: String?,
    val interventionId: String?,
    val outputPath: String?,
    val saveAsCbz: Boolean,
    val splitTallImages: Boolean,
    val splitTargetHeightPx: Int,
    val revision: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val pages: List<PageViewBody>,
    val mangaUrl: String?,
    val chapterUrl: String?,
    val coverUrl: String?,
    val inLibrary: Boolean,
    val libraryId: String?,
    val librarySourceId: String?,
    val outputRemoved: Boolean,
    val origin: String,
    val nsfw: Boolean,
) {
    companion object {
        fun of(value: JobView) =
            JobViewBody(
                value.id,
                value.sourceId,
                value.mangaId,
                value.chapterId,
                value.mangaTitle,
                value.chapterName,
                value.status,
                value.completedPages,
                value.sourcePageCount,
                value.outputFileCount,
                value.errorCode,
                value.warning,
                value.interventionId,
                value.outputPath,
                value.saveAsCbz,
                value.splitTallImages,
                value.splitTargetHeightPx,
                value.revision,
                value.createdAt,
                value.updatedAt,
                value.pages.map(PageViewBody::of),
                value.mangaUrl,
                value.chapterUrl,
                value.coverUrl,
                value.inLibrary,
                value.libraryId,
                value.librarySourceId,
                value.outputRemoved,
                value.origin,
                value.nsfw,
            )
    }
}
