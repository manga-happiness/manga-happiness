package app.mangahappiness.server.routes.reader

import app.mangahappiness.application.models.ProgressSave
import app.mangahappiness.application.models.StatusLookup
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.LibraryReading
import app.mangahappiness.domain.models.progress.NextReading
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.ReadingProgressRuleViolation
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.server.http.ApiError
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.requiredQuery
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import app.mangahappiness.server.payloads.ChapterProgressView
import app.mangahappiness.server.payloads.ReadingPositionView
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory

/**
 * The signed-in user's reading progress. Every route acts only on the caller's own rows and grants
 * nothing on downloads, the library or sources. Never cached.
 */
fun Route.readingProgressRoutes() {
    val progress = application.components.reading.readingProgress
    val readahead = application.components.reading.readahead

    get("/api/me/reading-progress") {
        val sourceId = call.requiredQuery("sourceId")
        val mangaId = call.requiredQuery("mangaId")
        val user = call.session().user
        val value = call.blocking { progress.work(user.id, sourceId, mangaId, libraryOnly = user.role == UserRole.READER) }
        call.respondFresh(WorkProgressView(value.chapters.map(ChapterProgressView::of), NextReadingView.of(value.next)))
    }

    get("/api/me/reading-progress/library") {
        val user = call.session().user.id
        call.respondFresh(call.blocking { progress.libraryReading(user) }.mapValues { LibraryReadingView.of(it.value) })
    }
    post("/api/me/reading-progress/statuses") {
        val user = call.session().user.id
        val body = call.receiveJson<List<StatusLookupRequest>>()
        if (body.size > MAX_STATUS_LOOKUPS || body.any { !it.valid() }) {
            return@post ApiErrors.respond(
                call,
                HttpStatusCode.BadRequest,
                ApiError(ReadingProgressRuleViolation.INVALID_CHAPTER),
                CacheControls.NO_STORE,
            )
        }
        val values = call.blocking { progress.statuses(user, body.map(StatusLookupRequest::lookup)) }
        call.respondFresh(values.map { statuses -> statuses.map { it.name.lowercase() } })
    }

    put("/api/me/reading-progress/position") {
        val body = call.receiveJson<PositionRequest>()
        val user = call.session().user
        val chapter = ChapterIdentity(body.sourceId, body.mangaId, body.chapterId)
        val position = ReadingPosition(body.sourcePage, body.part, body.imageIndex)
        val saved =
            call.blocking {
                progress.savePosition(user.id, chapter, position, body.baseRevision).also {
                    if (!it.conflict) {
                        runCatching { readahead.onPosition(user.id, user.role, chapter, position.imageIndex) }
                            .onFailure { readaheadLogger.warn("Could not admit reading readahead downloads") }
                    }
                }
            }
        call.answer(saved)
    }

    post("/api/me/reading-progress/complete") {
        val body = call.receiveJson<CompletionRequest>()
        val user = call.session().user.id
        val chapter = ChapterIdentity(body.sourceId, body.mangaId, body.chapterId)
        call.answer(call.blocking { progress.complete(user, chapter, body.baseRevision) })
    }

    put("/api/me/reading-progress/state") {
        val body = call.receiveJson<MarkRequest>()
        val user = call.session().user.id
        val chapter = ChapterIdentity(body.sourceId, body.mangaId, body.chapterId)
        call.answer(call.blocking { progress.mark(user, chapter, body.read) })
    }

    put("/api/me/reading-progress/state/previous") {
        val body = call.receiveJson<MarkPreviousRequest>()
        val user = call.session().user.id
        val chapter = ChapterIdentity(body.sourceId, body.mangaId, body.chapterId)
        call.blocking { progress.markPreviousRead(user, chapter) }
        call.respondNoContent(CacheControls.NO_STORE)
    }
}

fun StatusPagesConfig.readingProgressErrors() {
    exception<ReadingProgressRuleViolation> { call, error ->
        ApiErrors.respond(call, HttpStatusCode.BadRequest, ApiError(error.code), CacheControls.NO_STORE)
    }
}

private suspend fun ApplicationCall.answer(save: ProgressSave) {
    val view = save.progress?.let(ChapterProgressView::of)
    if (save.conflict) {
        return respondJson(ProgressConflictView(PROGRESS_CONFLICT, view), HttpStatusCode.Conflict, CacheControls.NO_STORE)
    }
    respondFresh(ProgressWriteView(view))
}

private const val PROGRESS_CONFLICT = "PROGRESS_CONFLICT"
private const val MAX_STATUS_LOOKUPS = 100

@Serializable
private data class StatusLookupRequest(
    val sourceId: String? = null,
    val mangaId: String? = null,
    val libraryId: String? = null,
    val chapterId: String? = null,
) {
    fun valid(): Boolean =
        (sourceId == null) == (mangaId == null) &&
            (libraryId != null || sourceId != null) &&
            listOfNotNull(sourceId, mangaId, libraryId, chapterId).all { it.isNotBlank() && it.length <= ChapterIdentity.MAX_ID }

    fun lookup(): StatusLookup = StatusLookup(sourceId?.let { MangaIdentity(it, checkNotNull(mangaId)) }, libraryId, chapterId)
}

@Serializable
private data class NextChapterView(
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val name: String,
    val number: String?,
) {
    companion object {
        fun of(value: Chapter) = NextChapterView(value.reference.sourceId, value.mangaId, value.reference.id, value.name, value.number)
    }
}

/** `start`, `continue`, `upToDate` or `unavailable`; a chapter only for the first two. */
@Serializable
private data class NextReadingView(
    val kind: String,
    val chapter: NextChapterView? = null,
    val position: ReadingPositionView? = null,
) {
    companion object {
        fun of(value: NextReading) =
            when (value) {
                is NextReading.Start -> {
                    NextReadingView("start", NextChapterView.of(value.chapter))
                }

                is NextReading.Continue -> {
                    NextReadingView("continue", NextChapterView.of(value.chapter), value.position?.let(ReadingPositionView::of))
                }

                NextReading.UpToDate -> {
                    NextReadingView("upToDate")
                }

                NextReading.Unavailable -> {
                    NextReadingView("unavailable")
                }
            }
    }
}

/** A library work's next action and how many of its listed chapters are not read. */
@Serializable
private data class LibraryReadingView(
    val next: NextReadingView,
    val unread: Int,
) {
    companion object {
        fun of(value: LibraryReading) = LibraryReadingView(NextReadingView.of(value.next), value.unread)
    }
}

@Serializable
private data class WorkProgressView(
    val chapters: List<ChapterProgressView>,
    val next: NextReadingView,
)

/** The answer of a write: the progress now stored, or null when the chapter has none. */
@Serializable
private data class ProgressWriteView(
    val progress: ChapterProgressView?,
)

@Serializable
private data class PositionRequest(
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val sourcePage: Int,
    val part: Int,
    val imageIndex: Int,
    val baseRevision: Long,
)

@Serializable
private data class CompletionRequest(
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val baseRevision: Long,
)

@Serializable
private data class MarkRequest(
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val read: Boolean,
)

@Serializable
private data class MarkPreviousRequest(
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
)

/** A save refused because it was based on another revision; [progress] is what is stored now. */
@Serializable
private data class ProgressConflictView(
    val code: String,
    val progress: ChapterProgressView?,
)

private val readaheadLogger = LoggerFactory.getLogger("app.mangahappiness.server.reading.readahead")
