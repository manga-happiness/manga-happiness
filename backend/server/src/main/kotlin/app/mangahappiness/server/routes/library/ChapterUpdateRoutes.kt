package app.mangahappiness.server.routes.library

import app.mangahappiness.application.models.ChapterUpdate
import app.mangahappiness.application.models.InvalidChapterUpdateQuery
import app.mangahappiness.server.http.InvalidRequest
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.chapterStatusFilter
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.queryBoolean
import app.mangahappiness.server.http.queryInt
import app.mangahappiness.server.http.requiredQuery
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.session
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import kotlinx.serialization.Serializable
import java.time.LocalDate

fun Route.chapterUpdateRoutes() {
    val updates = application.components.library.chapterUpdates

    get("/api/me/updates") {
        val owner = call.session().user.id
        val cursor = call.query("cursor")
        val limit = call.queryInt("limit", 30)
        val statuses = call.chapterStatusFilter()?.selected.orEmpty()
        val page =
            try {
                call.blocking { updates.page(owner, cursor, limit, statuses) }
            } catch (_: InvalidChapterUpdateQuery) {
                throw InvalidRequest()
            }
        call.respondFresh(ChapterUpdatePageView(page.items.map(ChapterUpdateView::of), page.nextCursor))
    }
    get("/api/me/updates/calendar") {
        val owner = call.session().user.id
        val from = call.requiredQuery("from").let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: throw InvalidRequest()
        val until = call.requiredQuery("until").let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: throw InvalidRequest()
        val statuses = call.chapterStatusFilter()?.selected.orEmpty()
        val hideNsfw = call.queryBoolean("hideNsfw", false)
        val forecasts =
            try {
                call.blocking { updates.upcomingReleases(owner, from, until, statuses, hideNsfw) }
            } catch (_: InvalidChapterUpdateQuery) {
                throw InvalidRequest()
            }
        call.respondFresh(
            UpcomingReleasesView(
                forecasts.map {
                    UpcomingReleaseView(it.libraryId, it.sourceId, it.title, it.coverUrl, it.predictedDate.toString())
                },
            ),
        )
    }
}

@Serializable
private data class UpcomingReleasesView(
    val items: List<UpcomingReleaseView>,
)

@Serializable
private data class UpcomingReleaseView(
    val libraryId: String,
    val sourceId: String,
    val title: String,
    val coverUrl: String?,
    val predictedDate: String,
)

@Serializable
private data class ChapterUpdatePageView(
    val items: List<ChapterUpdateView>,
    val nextCursor: String?,
)

@Serializable
private data class ChapterUpdateView(
    val libraryId: String,
    val workTitle: String,
    val sourceId: String,
    val mangaId: String,
    val bindingRevision: Long?,
    val availableAtSource: Boolean,
    val coverUrl: String?,
    val chapterKey: String,
    val chapterId: String,
    val chapterName: String,
    val discoveredAt: Long,
    val downloadState: String,
    val statuses: Set<String>,
) {
    companion object {
        fun of(item: ChapterUpdate): ChapterUpdateView =
            ChapterUpdateView(
                item.libraryId,
                item.workTitle,
                item.sourceId,
                item.mangaId,
                item.bindingRevision,
                item.availableAtSource,
                item.coverUrl,
                item.chapterKey,
                item.chapterId,
                item.chapterName,
                item.discoveredAt,
                item.downloadState.name,
                item.statuses.mapTo(linkedSetOf()) { it.name.lowercase() },
            )
    }
}
