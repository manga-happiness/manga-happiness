package app.mangahappiness.server.routes.imports

import app.mangahappiness.application.ChapterImportFailure
import app.mangahappiness.application.models.ImportBatchView
import app.mangahappiness.application.models.ImportElsewhere
import app.mangahappiness.application.models.ImportLimits
import app.mangahappiness.application.models.ImportSessionView
import app.mangahappiness.application.models.ImportWork
import app.mangahappiness.application.models.ImportWorkChapter
import app.mangahappiness.application.services.ChapterImportService
import app.mangahappiness.domain.models.imports.ChapterImportItem
import app.mangahappiness.domain.services.ChapterImportBusinessService
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.InvalidRequest
import app.mangahappiness.server.http.applicationPath
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.queryInt
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.request.receiveChannel
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.utils.io.discard
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.serialization.Serializable
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * The chapter import of curators and administrators. Each caller sees only their own drafts (another
 * user's draft is not found), and every curator and administrator sees and controls the server queue
 * and the history: pause, resume, cancel and move any import, alone or all at once. Files arrive one per request as a raw stream, with
 * the relative path in `X-Import-Path` (percent-encoded UTF-8), so nothing is buffered in memory.
 */
fun Route.chapterImportRoutes() {
    val imports = application.components.imports.service

    fun ApplicationCall.user(): String = session().user.id

    suspend fun ApplicationCall.respondSession(view: ImportSessionView) = respondFresh(ImportSessionResponse.of(view))

    route("/api/imports/chapters") {
        get("/limits") { call.respondFresh(ImportLimitsResponse.of(call.blocking { imports.limits() })) }
        // The queue in the order it applies imports, unpaginated: the space limit bounds it.
        get("/queue") { call.respondFresh(call.blocking { imports.queue() }.map(ImportBatchResponse::of)) }
        // The history paginated by the server, newest finished first.
        get("/history") {
            val page = call.queryInt("page", 1)
            val size = call.queryInt("size", HISTORY_SIZES.first())
            if (page < 1 || size !in HISTORY_SIZES) throw InvalidRequest()
            val history = call.blocking { imports.history(page, size) }
            call.respondFresh(ImportHistoryResponse(history.batches.map(ImportBatchResponse::of), page, size, history.total))
        }
        delete("/history") { call.respondFresh(ImportClearedResponse(call.blocking { imports.clearHistory() })) }
        // The caller's drafts with the space they and every pending import take.
        get("/drafts") {
            val user = call.user()
            val drafts = call.blocking { imports.drafts(user) }
            call.respondFresh(
                ImportDraftsResponse(
                    drafts.drafts.map(ImportBatchResponse::of),
                    drafts.space.ownDrafts,
                    drafts.space.total,
                    drafts.maxPendingBytes,
                ),
            )
        }
        post("/actions") {
            val action =
                when (call.receiveJson<ImportActionRequest>().action) {
                    "pause" -> ChapterImportService.QueueAction.PAUSE
                    "resume" -> ChapterImportService.QueueAction.RESUME
                    "cancel" -> ChapterImportService.QueueAction.CANCEL
                    else -> throw InvalidRequest()
                }
            call.respondFresh(ImportActionResponse(call.blocking { imports.changeAll(action) }))
        }
        post {
            val user = call.user()
            val started = call.blocking { imports.start(user) }
            call.respondJson(ImportSessionResponse.of(started), HttpStatusCode.Created, CacheControls.NO_STORE)
        }
        get("/works") { call.respondFresh(call.blocking { imports.works() }.map(ImportWorkResponse::of)) }
        get("/works/{libraryId}/chapters") {
            val libraryId = call.pathParameter("libraryId")
            call.respondFresh(call.blocking { imports.chapters(libraryId) }.map(ImportChapterResponse::of))
        }
        get("/{sessionId}") {
            val user = call.user()
            val sessionId = call.pathParameter("sessionId")
            call.respondSession(call.blocking { imports.session(user, sessionId) })
        }
        // Streams one file of the upload straight to the session's staging folder.
        put("/{sessionId}/files") {
            val sessionId = call.pathParameter("sessionId")
            val encodedPath =
                call.request.headers["X-Import-Path"] ?: return@put ApiErrors.framework(call, HttpStatusCode.BadRequest)
            val user = call.user()
            val path =
                try {
                    URLDecoder.decode(encodedPath, StandardCharsets.UTF_8)
                } catch (_: IllegalArgumentException) {
                    throw ChapterImportFailure(ChapterImportFailure.INVALID_PATH)
                }
            val length =
                call.request.headers[HttpHeaders.ContentLength]
                    ?.toLongOrNull()
                    ?.takeIf { it >= 0 }
            val channel = call.receiveChannel()
            val received =
                try {
                    call.blocking { imports.upload(user, sessionId, path, length, channel.toInputStream()) }
                } catch (failure: ChapterImportFailure) {
                    // Like the servlet container before, read a bounded rest of a refused body so the
                    // client receives the answer instead of a reset connection.
                    runCatching { channel.discard(REFUSED_BODY_SWALLOW) }
                    throw failure
                }
            call.respondFresh(ImportUploadResponse(received.path, received.bytes, received.replacedBytes != null))
        }
        post("/{sessionId}/analyze") {
            val user = call.user()
            val sessionId = call.pathParameter("sessionId")
            call.respondSession(call.blocking { imports.analyze(user, sessionId) })
        }
        post("/{sessionId}/items/assign") {
            val user = call.user()
            val sessionId = call.pathParameter("sessionId")
            val body = call.receiveJson<ImportAssignRequest>()
            call.respondSession(call.blocking { imports.assign(user, sessionId, body.itemIds, body.libraryId) })
        }
        post("/{sessionId}/items/accept-suggestions") {
            val user = call.user()
            val sessionId = call.pathParameter("sessionId")
            val body = call.receiveJson<ImportItemsRequest>()
            call.respondSession(call.blocking { imports.acceptSuggestions(user, sessionId, body.itemIds) })
        }
        post("/{sessionId}/items/clear") {
            val user = call.user()
            val sessionId = call.pathParameter("sessionId")
            val body = call.receiveJson<ImportItemsRequest>()
            call.respondSession(call.blocking { imports.clear(user, sessionId, body.itemIds) })
        }
        post("/{sessionId}/items/mark") {
            val user = call.user()
            val sessionId = call.pathParameter("sessionId")
            val body = call.receiveJson<ImportMarkRequest>()
            call.respondSession(call.blocking { imports.mark(user, sessionId, body.itemIds, body.marked) })
        }
        post("/{sessionId}/items/{itemId}/chapter") {
            val user = call.user()
            val sessionId = call.pathParameter("sessionId")
            val itemId = call.pathParameter("itemId")
            val body = call.receiveJson<ImportChapterRequest>()
            val chapterId = body.chapterId
            val local = body.local
            val view =
                when {
                    chapterId != null && local == null -> {
                        call.blocking { imports.chooseChapter(user, sessionId, itemId, body.libraryId, chapterId) }
                    }

                    chapterId == null && local != null -> {
                        call.blocking { imports.chooseLocal(user, sessionId, itemId, body.libraryId, local.number, local.name) }
                    }

                    // Neither or both: a malformed request, as one without the chapter always was.
                    else -> {
                        throw InvalidRequest()
                    }
                }
            call.respondSession(view)
        }
        post("/{sessionId}/options") {
            val user = call.user()
            val sessionId = call.pathParameter("sessionId")
            val body = call.receiveJson<ImportOptionsRequest>()
            call.respondSession(call.blocking { imports.replaceExisting(user, sessionId, body.replaceExisting) })
        }
        post("/{sessionId}/confirm") {
            val user = call.user()
            val sessionId = call.pathParameter("sessionId")
            val body = call.receiveJson<ImportOptionsRequest>()
            call.respondSession(call.blocking { imports.confirm(user, sessionId, body.replaceExisting) })
        }
        post("/{sessionId}/move") {
            val sessionId = call.pathParameter("sessionId")
            val body = call.receiveJson<ImportMoveRequest>()
            call.blocking { imports.move(sessionId, body.after) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
        post("/{sessionId}/pause") {
            val sessionId = call.pathParameter("sessionId")
            call.blocking { imports.pause(sessionId) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
        post("/{sessionId}/resume") {
            val sessionId = call.pathParameter("sessionId")
            call.blocking { imports.resume(sessionId) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
        // Puts a finished import back in the queue with only the chapters that failed.
        post("/{sessionId}/retry") {
            val sessionId = call.pathParameter("sessionId")
            call.blocking { imports.retry(sessionId) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
        post("/{sessionId}/cancel") {
            val sessionId = call.pathParameter("sessionId")
            call.blocking { imports.cancel(sessionId) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
        // Removes a finished import from the history; the chapters it imported stay downloaded.
        delete("/{sessionId}") {
            val sessionId = call.pathParameter("sessionId")
            call.blocking { imports.removeFromHistory(sessionId) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
        post("/{sessionId}/discard") {
            val user = call.user()
            val sessionId = call.pathParameter("sessionId")
            call.blocking { imports.discard(user, sessionId) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
    }
}

/**
 * Import failures. The settings screen answers every failure as `400`; the import itself maps each
 * code to its status and carries the exceeded limit.
 */
fun StatusPagesConfig.chapterImportErrors() {
    exception<ChapterImportFailure> { call, error ->
        if (call.applicationPath().startsWith("/api/settings/imports")) {
            return@exception call.respondJson(ChapterImportError(error.code), HttpStatusCode.BadRequest, CacheControls.NO_STORE)
        }
        val status =
            when (error.code) {
                ChapterImportFailure.SESSION_NOT_FOUND, ChapterImportFailure.ITEM_NOT_FOUND -> {
                    HttpStatusCode.NotFound
                }

                ChapterImportFailure.FILE_TOO_LARGE, ChapterImportFailure.SESSION_TOO_LARGE,
                ChapterImportFailure.TOO_MANY_FILES, ChapterImportFailure.TOO_MANY_ITEMS,
                ChapterImportFailure.PENDING_SPACE_FULL,
                -> {
                    HttpStatusCode.PayloadTooLarge
                }

                ChapterImportFailure.INVALID_PATH, ChapterImportFailure.NAME_TOO_LONG,
                ChapterImportFailure.UNSUPPORTED_FILE, ChapterImportFailure.UPLOAD_INCOMPLETE,
                ChapterImportFailure.INVALID_LOCAL_CHAPTER, ChapterImportFailure.INVALID_PAGE,
                -> {
                    HttpStatusCode.BadRequest
                }

                ChapterImportFailure.STORAGE_UNAVAILABLE -> {
                    HttpStatusCode.ServiceUnavailable
                }

                else -> {
                    HttpStatusCode.Conflict
                }
            }
        if (status.value >= 500) ApiErrors.logServerFailure(call, status, error.code)
        call.respondJson(ChapterImportError(error.code, error.limit, error.draftBytes, error.otherBytes), status, CacheControls.NO_STORE)
    }
}

/** The page sizes of the import history; the first is the default. */
private val HISTORY_SIZES = listOf(20, 50, 100)

/** Bytes of a refused upload still read so the client gets the error answer (the former container's limit). */
private const val REFUSED_BODY_SWALLOW = 2L * 1024 * 1024

@Serializable
private data class ImportLimitsResponse(
    val maxFileBytes: Long,
    val maxSessionBytes: Long,
    val maxFiles: Int,
    val maxItems: Int,
    val expiryMillis: Long,
    val maxPendingBytes: Long,
) {
    companion object {
        fun of(limits: ImportLimits) =
            ImportLimitsResponse(
                limits.maxFileBytes,
                limits.maxSessionBytes,
                limits.maxFiles,
                limits.maxItems,
                limits.expiryMillis,
                limits.maxPendingBytes,
            )
    }
}

@Serializable
private data class ImportIdentityResponse(
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val number: String?,
)

@Serializable
private data class ImportAssignmentResponse(
    val libraryId: String,
    val chapterId: String?,
    val origin: String,
    val chapterChosen: Boolean,
    /** The local chapter the item creates, when the work lists none for it. */
    val local: ImportLocalChapterBody? = null,
)

/** A local chapter as the review shows and sends it: its displayed number, if any, and its name. */
@Serializable
private data class ImportLocalChapterBody(
    val number: String? = null,
    val name: String,
)

@Serializable
private data class ImportChapterResponse(
    val id: String,
    val name: String,
    val number: String?,
    val canonicalNumber: String?,
    val downloaded: Boolean,
    /** A version a repost replaced; the work lists its replacement now. */
    val previousVersion: Boolean,
    /** A local chapter an earlier import created; the source does not list it. */
    val local: Boolean,
) {
    companion object {
        fun of(chapter: ImportWorkChapter) =
            ImportChapterResponse(
                chapter.id,
                chapter.name,
                chapter.number,
                chapter.canonicalNumber,
                chapter.downloaded,
                chapter.previousVersion,
                chapter.local,
            )
    }
}

@Serializable
private data class ImportResultResponse(
    val outcome: String,
    val reason: String?,
    val jobId: String?,
)

/** One item as the review shows it; names of files, works and chapters are as received. */
@Serializable
private data class ImportItemResponse(
    val id: String,
    val position: Int,
    val path: String,
    val name: String,
    val kind: String,
    val bytes: Long,
    val imageCount: Int,
    val invalidReason: String?,
    val identity: ImportIdentityResponse?,
    val comicSeries: String?,
    val comicNumber: String?,
    /** The `Title` of the item's `ComicInfo.xml`. */
    val comicTitle: String?,
    val folderTitle: String?,
    val chapterName: String,
    val number: String?,
    val suggestedLibraryId: String?,
    val suggestionLayer: String?,
    val assignment: ImportAssignmentResponse?,
    val chapter: ImportChapterResponse?,
    val marked: Boolean,
    val conflict: Boolean,
    val result: ImportResultResponse?,
    /** Other imports of the queue that also import this item's chapter, in queue order. */
    val elsewhere: List<ImportElsewhereResponse> = emptyList(),
)

/** Another import of the queue with the same chapter: its owner and its place, counted from 1. */
@Serializable
private data class ImportElsewhereResponse(
    val sessionId: String,
    val ownerName: String?,
    val position: Int,
) {
    companion object {
        fun of(other: ImportElsewhere) = ImportElsewhereResponse(other.sessionId, other.ownerName, other.position)
    }
}

@Serializable
private data class ImportSessionResponse(
    val id: String,
    val state: String,
    val replaceExisting: Boolean,
    val uploadedFiles: Int,
    val uploadedBytes: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val expiresAt: Long,
    val limits: ImportLimitsResponse,
    val blockers: List<String>,
    val items: List<ImportItemResponse>,
    val works: Map<String, String>,
    val ownerName: String?,
    /** Whether the queue is applying it now, also while its pause or cancellation waits for the current chapter. */
    val running: Boolean,
    /** Its place in the queue, counted from 1 in the order the queue shows. */
    val queuePlace: Int?,
    val queuedAt: Long?,
    val finishedAt: Long?,
    /** Whether its failed chapters can be imported again from the files it kept. */
    val retryable: Boolean = false,
) {
    companion object {
        fun of(view: ImportSessionView): ImportSessionResponse {
            val session = view.session
            return ImportSessionResponse(
                session.id,
                session.state.name,
                session.replaceExisting,
                session.uploadedFiles,
                session.uploadedBytes,
                session.createdAt,
                session.updatedAt,
                session.expiresAt,
                ImportLimitsResponse.of(view.limits),
                view.blockers.map { it.name }.sorted(),
                view.items.map { item(it, view) },
                view.works,
                view.ownerName,
                view.running,
                view.queuePlace,
                session.queuedAt,
                session.finishedAt,
                view.retryable,
            )
        }

        private fun item(
            item: ChapterImportItem,
            view: ImportSessionView,
        ) = ImportItemResponse(
            item.id,
            item.position,
            item.path,
            ChapterImportBusinessService.itemName(item.path, item.kind),
            item.kind.name,
            item.bytes,
            item.imageCount,
            item.invalidReason,
            item.detection.identity?.let { ImportIdentityResponse(it.sourceId, it.mangaId, it.chapterId, it.number) },
            item.detection.comicSeries,
            item.detection.comicNumber,
            item.detection.comicTitle,
            item.detection.folderTitle,
            item.detection.chapterName,
            view.numbers[item.id],
            item.suggestedLibraryId,
            item.suggestionLayer?.name,
            item.assignment?.let { assignment ->
                ImportAssignmentResponse(
                    assignment.libraryId,
                    assignment.chapterId,
                    assignment.origin.name,
                    assignment.chapterChosen,
                    assignment.local?.let { ImportLocalChapterBody(it.number, it.name) },
                )
            },
            view.chapters[item.id]?.let(ImportChapterResponse::of),
            item.marked,
            item.id in view.conflicts,
            item.result?.let { ImportResultResponse(it.outcome.name, it.reason, it.jobId) },
            view.elsewhere[item.id].orEmpty().map(ImportElsewhereResponse::of),
        )
    }
}

@Serializable
private data class ImportWorkResponse(
    val libraryId: String,
    val title: String,
    val sourceId: String,
    val nsfw: Boolean,
    val alternativeTitles: List<String>,
) {
    companion object {
        fun of(work: ImportWork) = ImportWorkResponse(work.libraryId, work.title, work.sourceId, work.nsfw, work.alternativeTitles)
    }
}

@Serializable
private data class ImportUploadResponse(
    val path: String,
    val bytes: Long,
    val replaced: Boolean,
)

@Serializable
private data class ImportItemsRequest(
    val itemIds: List<String> = emptyList(),
)

@Serializable
private data class ImportAssignRequest(
    val itemIds: List<String> = emptyList(),
    val libraryId: String,
)

@Serializable
private data class ImportMarkRequest(
    val itemIds: List<String> = emptyList(),
    val marked: Boolean,
)

@Serializable
private data class ImportChapterRequest(
    val libraryId: String? = null,
    /** A chapter of the work's list; exactly one of it and [local] is sent. */
    val chapterId: String? = null,
    /** A local chapter to create, for a chapter the source does not list. */
    val local: ImportLocalChapterBody? = null,
)

@Serializable
private data class ImportOptionsRequest(
    val replaceExisting: Boolean = false,
)

/**
 * An import as the queue, the history and the drafts list it: its owner, its counts by outcome,
 * the titles of the works it goes into and whether the queue is applying it now.
 */
@Serializable
private data class ImportBatchResponse(
    val id: String,
    val state: String,
    val ownerName: String?,
    val running: Boolean,
    /** Whether its failed chapters can be imported again from the files it kept. */
    val retryable: Boolean,
    val replaceExisting: Boolean,
    val uploadedFiles: Int,
    val uploadedBytes: Long,
    val items: Int,
    val marked: Int,
    val handled: Int,
    val outcomes: Map<String, Int>,
    /** The typed reasons of each outcome with how many items gave them, such as why items failed. */
    val reasons: Map<String, Map<String, Int>> = emptyMap(),
    val titles: List<String>,
    val createdAt: Long,
    val updatedAt: Long,
    val queuedAt: Long?,
    val finishedAt: Long?,
) {
    companion object {
        fun of(batch: ImportBatchView): ImportBatchResponse {
            val session = batch.session
            return ImportBatchResponse(
                session.id,
                session.state.name,
                batch.ownerName,
                batch.running,
                batch.retryable,
                session.replaceExisting,
                session.uploadedFiles,
                session.uploadedBytes,
                batch.counts.items,
                batch.counts.marked,
                batch.counts.handled,
                batch.counts.outcomes
                    .mapKeys { it.key.name }
                    .toSortedMap(),
                batch.counts.reasons
                    .mapKeys { it.key.name }
                    .mapValues { it.value.toSortedMap() }
                    .toSortedMap(),
                batch.titles,
                session.createdAt,
                session.updatedAt,
                session.queuedAt,
                session.finishedAt,
            )
        }
    }
}

@Serializable
private data class ImportHistoryResponse(
    val batches: List<ImportBatchResponse>,
    val page: Int,
    val size: Int,
    val total: Int,
)

/** The caller's drafts, the bytes they take, the bytes every pending import takes and the shared limit. */
@Serializable
private data class ImportDraftsResponse(
    val drafts: List<ImportBatchResponse>,
    val draftBytes: Long,
    val pendingBytes: Long,
    val maxPendingBytes: Long,
)

@Serializable
private data class ImportActionRequest(
    val action: String,
)

@Serializable
private data class ImportActionResponse(
    val changed: Int,
)

@Serializable
private data class ImportClearedResponse(
    val removed: Int,
)

/** Where a queued import goes: right after [after], or to the start of the queue when it is null. */
@Serializable
private data class ImportMoveRequest(
    val after: String? = null,
)

/**
 * Error body of the chapter import and its settings; a refusal by the pending space also carries
 * the bytes the caller's drafts take and the bytes everything else pending takes.
 */
@Serializable
private data class ChapterImportError(
    val code: String,
    val limit: Long? = null,
    val draftBytes: Long? = null,
    val otherBytes: Long? = null,
)
