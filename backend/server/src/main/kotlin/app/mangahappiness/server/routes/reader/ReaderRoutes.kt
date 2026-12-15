package app.mangahappiness.server.routes.reader

import app.mangahappiness.application.ReaderFailure
import app.mangahappiness.application.models.ReaderChapter
import app.mangahappiness.application.models.ReaderChapterRef
import app.mangahappiness.application.models.ReaderImage
import app.mangahappiness.application.models.ReaderImageContent
import app.mangahappiness.application.models.ReaderVerification
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.services.ChapterCommentsBusinessService
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.InvalidRequest
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.requiredQuery
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.respondStream
import app.mangahappiness.server.http.session
import app.mangahappiness.server.payloads.ChapterProgressView
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import java.io.FilterInputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The reader API, open to every role. Downloaded images are immutable, validated by their SHA-256
 * and the encoding they are served in, and privately cacheable; online images are never cached and
 * their transfer and conversion are cancelled when the client leaves before the end or abandons the
 * image explicitly.
 */
fun Route.readerRoutes() {
    val components = application.components
    val reader = components.reading.reader
    val progress = components.reading.readingProgress
    val removal = components.library.automaticRemoval

    get("/api/reader/chapters") {
        val sourceId = call.requiredQuery("sourceId")
        val mangaId = call.requiredQuery("mangaId")
        val chapterId = call.requiredQuery("chapterId")
        val visitId = call.request.queryParameters["visitId"]?.let(::readerVisitId)
        val user = call.session().user
        val view =
            runInterruptible(components.blocking) {
                val opened = reader.open(user.id, sourceId, mangaId, chapterId, user.role, visitId)
                val identity = ChapterIdentity(sourceId, mangaId, chapterId)
                // Going back to a chapter whose removal is pending keeps its files.
                runCatching { removal.opened(user.id, identity) }
                ReaderChapterView.of(opened, progress.chapter(user.id, identity))
            }
        call.respondFresh(view)
    }
    post("/api/reader/visits/{visitId}/cancel") {
        val visitId = readerVisitId(call.pathParameter("visitId"))
        val user = call.session().user.id
        call.blocking { reader.closeVisit(user, visitId) }
        call.respondNoContent(CacheControls.NO_STORE)
    }
    get("/api/reader/readings/{readingId}/images/{index}") {
        val readingId = call.pathParameter("readingId")
        val index = call.pathParameter("index").toIntOrNull() ?: throw InvalidRequest()
        val user = call.session().user
        val ifNoneMatch = call.request.headers[HttpHeaders.IfNoneMatch]
        var held: String? = null
        // A cancelled call interrupts the wait and the conversion, which cancels the image in the runner.
        val content =
            runInterruptible(components.blocking) {
                // A downloaded image the client holds in the encoding it would be served in is not converted.
                reader.imageUnlessHeld(user.id, readingId, index, user.role) { checksum, token ->
                    val etag = etag(checksum, token)
                    matches(ifNoneMatch, etag).also { if (it) held = etag }
                }
            }
        if (content == null) {
            call.response.headers.append(HttpHeaders.ETag, checkNotNull(held))
            call.response.headers.append(HttpHeaders.CacheControl, IMMUTABLE_PRIVATE)
            return@get call.respond(HttpStatusCode.NotModified)
        }
        val checksum = content.checksum
        if (checksum == null) {
            call.response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_STORE)
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            return@get call.respondStream(content.contentType, content.contentLength, CancellingInput(content))
        }
        call.response.headers.append(HttpHeaders.ETag, etag(checksum, content.encodingToken))
        call.response.headers.append(HttpHeaders.CacheControl, IMMUTABLE_PRIVATE)
        call.response.headers.append("X-Content-Type-Options", "nosniff")
        call.respondStream(content.contentType, content.contentLength, content.input)
    }
    // The reader gave up on an online image: the engine does not notice a client that leaves while
    // the image is not ready, so the reader says so and its runner operation is cancelled.
    delete("/api/reader/readings/{readingId}/images/{index}") {
        val readingId = call.pathParameter("readingId")
        val index = call.pathParameter("index").toIntOrNull() ?: throw InvalidRequest()
        val user = call.session().user.id
        call.blocking { reader.abandonImage(user, readingId, index) }
        call.respondNoContent(CacheControls.NO_STORE)
    }
    // The reader closed: cancel its visit and run its pending automatic removals.
    post("/api/reader/close") {
        val visitId = call.request.queryParameters["visitId"]?.let(::readerVisitId)
        val user = call.session().user.id
        call.blocking {
            if (visitId != null) reader.closeVisit(user, visitId)
            removal.readingClosed(user)
        }
        call.respondNoContent()
    }
    get("/api/reader/verifications/{id}") {
        val id = call.pathParameter("id")
        val user = call.session().user.id
        call.respondFresh(ReaderVerificationView.of(call.blocking { reader.verification(user, id) }))
    }
}

private val READER_VISIT_ID = Regex("[a-f0-9]{32}")

private fun readerVisitId(value: String): String = value.takeIf(READER_VISIT_ID::matches) ?: throw InvalidRequest()

fun StatusPagesConfig.readerErrors() {
    exception<ReaderFailure> { call, error ->
        val status =
            when (error.code) {
                ReaderFailure.READING_EXPIRED -> HttpStatusCode.Gone
                ReaderFailure.VERIFICATION_REQUIRED -> HttpStatusCode.Conflict
                ReaderFailure.INVALID_IMAGE -> HttpStatusCode.BadGateway
                else -> HttpStatusCode.NotFound
            }
        if (status.value >= 500) ApiErrors.logServerFailure(call, status, error.code)
        call.respondJson(
            ReaderErrorView.serializer(),
            ReaderErrorView(error.code, error.reason, error.verification?.let(ReaderVerificationView::of)),
            status,
            CacheControls.NO_STORE,
        )
    }
}

/**
 * Downloaded images are immutable: a year of private caching, validated by their SHA-256 and the
 * encoding they are served in.
 */
private const val IMMUTABLE_PRIVATE = "max-age=31536000, private, immutable"

/**
 * The ETag of a downloaded image: its SHA-256, plus the token of the encoding the real-time
 * conversion serves it in, so the tag of an image served as stored is the one from before conversions.
 */
private fun etag(
    checksum: String,
    token: String,
): String = if (token.isEmpty()) "\"$checksum\"" else "\"$checksum.$token\""

/** Whether an `If-None-Match` value names [etag] (weak or strong) or any representation. */
private fun matches(
    ifNoneMatch: String?,
    etag: String,
): Boolean = ifNoneMatch != null && ifNoneMatch.split(',').any { it.trim().removePrefix("W/") == etag || it.trim() == "*" }

@Serializable
private data class ReaderChapterRefView(
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val name: String,
    val number: String?,
    val origin: String?,
    val unavailableReason: String?,
) {
    companion object {
        fun of(value: ReaderChapterRef) =
            ReaderChapterRefView(
                value.sourceId,
                value.mangaId,
                value.chapterId,
                value.name,
                value.number,
                value.origin?.wire,
                value.unavailableReason,
            )
    }
}

@Serializable
private data class ReaderWorkView(
    val title: String,
    val libraryId: String?,
)

@Serializable
private data class ReaderImageView(
    val index: Int,
    val sourcePage: Int,
    val part: Int,
    val width: Int?,
    val height: Int?,
    val contentType: String?,
) {
    companion object {
        fun of(value: ReaderImage) =
            ReaderImageView(value.index, value.sourcePage, value.part, value.width, value.height, value.contentType)
    }
}

/** A chapter opened in the reader; download jobs, page references and paths never appear here. */
@Serializable
private data class ReaderChapterView(
    val origin: String,
    val readingId: String,
    val chapter: ReaderChapterRefView,
    val work: ReaderWorkView,
    val images: List<ReaderImageView>,
    val previous: ReaderChapterRefView?,
    val next: ReaderChapterRefView?,
    /** The caller's own progress in this chapter, or null when it was never opened. */
    val progress: ChapterProgressView? = null,
    /** Public HTTP(S) address of this chapter's discussion on the source site, when known. */
    val commentsUrl: String? = null,
    /** Online images the reader transfers at the same time; absent for downloaded chapters. */
    val onlineConcurrency: Int? = null,
) {
    companion object {
        fun of(
            value: ReaderChapter,
            progress: ChapterProgress? = null,
        ) = ReaderChapterView(
            value.origin.wire,
            value.readingId,
            ReaderChapterRefView.of(value.chapter),
            ReaderWorkView(value.workTitle, value.libraryId),
            value.images.map(ReaderImageView::of),
            value.previous?.let(ReaderChapterRefView::of),
            value.next?.let(ReaderChapterRefView::of),
            progress?.let(ChapterProgressView::of),
            ChapterCommentsBusinessService.publicUrl(value.commentsUrl),
            value.onlineConcurrency,
        )
    }
}

@Serializable
private data class ReaderVerificationView(
    val verificationId: String,
    val state: String,
    val expiresAt: Long?,
    /** Why the verification ended, once its state is terminal. */
    val endReason: String?,
) {
    companion object {
        fun of(value: ReaderVerification) = ReaderVerificationView(value.id, value.state, value.expiresAt, value.endReason)
    }
}

@Serializable
private data class ReaderErrorView(
    val code: String,
    val reason: String? = null,
    val verification: ReaderVerificationView? = null,
)

/** Cancels the runner transfer when the response stops before the image was read to its end. */
private class CancellingInput(
    private val content: ReaderImageContent,
) : FilterInputStream(content.input) {
    private val finished = AtomicBoolean(false)

    override fun read(): Int = track(super.read())

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int = track(super.read(buffer, offset, length))

    private fun track(result: Int): Int {
        if (result < 0) finished.set(true)
        return result
    }

    override fun close() {
        try {
            if (!finished.get()) content.cancel()
        } finally {
            try {
                super.close()
            } catch (_: IOException) {
                // The transfer was already cancelled.
            }
        }
    }
}
