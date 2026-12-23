package app.mangahappiness.server.routes.readingapi

import app.mangahappiness.application.ReadingApiFailure
import app.mangahappiness.application.models.ReadingChapter
import app.mangahappiness.application.models.ReadingWork
import app.mangahappiness.application.models.ReadingWorkSummary
import app.mangahappiness.domain.services.WorkNsfwBusinessService
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.readingClient
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondStream
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable

/**
 * Reading API v1, authenticated only by `X-API-Key`. It serves the shared library from
 * persisted metadata, stored covers and verified downloads; every response, images included, is
 * `no-store`, because each request revalidates the key and the content.
 */
fun Route.readingApiRoutes() {
    val reading = application.components.reading.readingApi

    fun ApplicationCall.owner(): String = readingClient().user.id

    route("/api/reading/v1") {
        get("/manga") {
            val owner = call.owner()
            val page = number(call.query("page"), 1)
            val size = number(call.query("size"), DEFAULT_SIZE)
            val q = call.query("q")
            val downloaded = flag(call.query("downloaded"))
            val catalog = call.blocking { reading.catalog(owner, q, page, size, downloaded) }
            call.respondFresh(ReadingCatalogView(catalog.works.map(::summary), catalog.page, catalog.size, catalog.hasNextPage))
        }
        get("/manga/{libraryId}") {
            val owner = call.owner()
            val libraryId = call.pathParameter("libraryId")
            val work = call.blocking { reading.work(owner, libraryId) }
            val manga = work.entry.snapshot.details.manga
            call.respondFresh(
                ReadingMangaView(
                    work.libraryId,
                    manga.title,
                    manga.description,
                    manga.genres,
                    manga.status,
                    coverUrl(work),
                    "manga/${work.libraryId}/chapters",
                    WorkNsfwBusinessService.effective(work.entry),
                    work.entry.metadata.alternativeTitles,
                ),
            )
        }
        get("/manga/{libraryId}/cover") {
            val owner = call.owner()
            val libraryId = call.pathParameter("libraryId")
            val cover = call.blocking { reading.cover(owner, libraryId) }
            val input = call.blocking { cover.open() }
            call.response.headers.append("Cache-Control", CacheControls.NO_STORE)
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            call.respondStream(cover.contentType, cover.length, input)
        }
        get("/manga/{libraryId}/chapters") {
            val owner = call.owner()
            val libraryId = call.pathParameter("libraryId")
            val chapters = call.blocking { reading.chapters(owner, libraryId) }
            call.respondFresh(ReadingChapterListView(chapters.map(::chapter)))
        }
        get("/chapters/{chapterId}/pages") {
            val owner = call.owner()
            val chapterId = call.pathParameter("chapterId")
            val pages = call.blocking { reading.pages(owner, chapterId) }
            call.respondFresh(
                ReadingPageListView(
                    pages.chapterId,
                    pages.version,
                    pages.pages.map {
                        ReadingPageView(it.id, it.index, "chapters/${pages.chapterId}/pages/${it.id}", it.width, it.height, it.contentType)
                    },
                ),
            )
        }
        // Streams the verified bytes, converted or as stored; a client that leaves closes the file through
        // the response, and one that leaves before interrupts the wait for a conversion slot and the conversion.
        get("/chapters/{chapterId}/pages/{pageId}") {
            val owner = call.owner()
            val chapterId = call.pathParameter("chapterId")
            val pageId = call.pathParameter("pageId")
            val content = runInterruptible(call.components.blocking) { reading.image(owner, chapterId, pageId) }
            call.response.headers.append("Cache-Control", CacheControls.NO_STORE)
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            call.respondStream(content.contentType, content.contentLength, content.input)
        }
    }
}

fun StatusPagesConfig.readingApiErrors() {
    exception<ReadingApiFailure> { call, error ->
        val status =
            when (error.code) {
                ReadingApiFailure.INVALID_REQUEST -> HttpStatusCode.BadRequest
                ReadingApiFailure.STALE_PAGE -> HttpStatusCode.Gone
                else -> HttpStatusCode.NotFound
            }
        call.respondJson(ReadingErrorView.serializer(), ReadingErrorView(error.code), status, CacheControls.NO_STORE)
    }
}

private fun summary(work: ReadingWorkSummary) =
    ReadingMangaSummaryView(
        work.libraryId,
        work.title,
        "manga/${work.libraryId}",
        work.cover?.let { "manga/${work.libraryId}/cover?v=${it.version}" },
        work.nsfw,
    )

private fun coverUrl(work: ReadingWork) = work.cover?.let { "manga/${work.libraryId}/cover?v=${it.version}" }

private fun chapter(chapter: ReadingChapter) =
    ReadingChapterView(
        chapter.id,
        chapter.name,
        chapter.number,
        chapter.uploadedAt,
        chapter.downloadedAt,
        chapter.pageCount,
        "chapters/${chapter.id}/pages",
    )

private fun number(
    value: String?,
    default: Int,
): Int {
    if (value == null) return default
    return value.takeIf { it.length <= 9 && it.all(Char::isDigit) }?.toIntOrNull()
        ?: throw ReadingApiFailure(ReadingApiFailure.INVALID_REQUEST)
}

/** An optional boolean query parameter: absent is false, and only `true` and `false` are accepted. */
private fun flag(value: String?): Boolean =
    when (value) {
        null, "false" -> false
        "true" -> true
        else -> throw ReadingApiFailure(ReadingApiFailure.INVALID_REQUEST)
    }

private const val DEFAULT_SIZE = 20

/**
 * A work of the shared library. Links are relative references resolved against the API base URL
 * (`{server}/api/reading/v1/`), so they keep the server and any proxy prefix the client configured.
 */
@Serializable
private data class ReadingMangaSummaryView(
    val id: String,
    val title: String,
    val url: String,
    val coverUrl: String?,
    /** Whether the work is NSFW: its own classification or its installed source's; never a filter. */
    val nsfw: Boolean,
)

@Serializable
private data class ReadingCatalogView(
    val items: List<ReadingMangaSummaryView>,
    val page: Int,
    val size: Int,
    val hasNextPage: Boolean,
)

@Serializable
private data class ReadingMangaView(
    val id: String,
    val title: String,
    val description: String?,
    val genres: List<String>,
    /** `ongoing`, `completed`, `hiatus`, `cancelled` or `unknown`; null when the source never said. */
    val status: String?,
    val coverUrl: String?,
    val chaptersUrl: String,
    val nsfw: Boolean,
    /** The other names of the work, in the order the library shows them; empty when it has none. */
    val alternativeTitles: List<String>,
)

@Serializable
private data class ReadingChapterView(
    val id: String,
    val name: String,
    val number: String?,
    val uploadedAt: String?,
    val downloadedAt: Long,
    val pageCount: Int,
    val pagesUrl: String,
)

@Serializable
private data class ReadingChapterListView(
    val items: List<ReadingChapterView>,
)

@Serializable
private data class ReadingPageView(
    val id: String,
    val index: Int,
    val url: String,
    val width: Int,
    val height: Int,
    val contentType: String,
)

@Serializable
private data class ReadingPageListView(
    val chapterId: String,
    val version: String,
    val pages: List<ReadingPageView>,
)

@Serializable
private data class ReadingErrorView(
    val code: String,
)
