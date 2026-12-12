package app.mangahappiness.server.routes.trackers

import app.mangahappiness.application.models.TrackerSyncResult
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.application.services.TrackerSyncService
import app.mangahappiness.domain.models.tracker.TrackerEntry
import app.mangahappiness.domain.models.tracker.TrackerListStatus
import app.mangahappiness.domain.models.tracker.TrackerRuleViolation
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.requiredQuery
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable
import java.time.LocalDate

/**
 * The signed-in user's work links and their synchronization, open to every role and limited to
 * the caller's own connections. Never cached.
 */
fun Route.trackerLinkRoutes() {
    val sync = application.components.trackers.sync
    route("/api/me/tracker-links") {
        get {
            val sourceId = call.requiredQuery("sourceId")
            val mangaId = call.requiredQuery("mangaId")
            val user = call.session().user.id
            call.respondFresh(TrackerLinksView(call.blocking { sync.links(user, sourceId, mangaId) }.map(TrackerLinkView::of)))
        }
        put {
            val sourceId = call.requiredQuery("sourceId")
            val mangaId = call.requiredQuery("mangaId")
            val body = call.receiveJson<TrackerLinkRequest>()
            val user = call.session().user.id
            val work = TrackerWork(body.remoteId.trim(), body.title.trim(), url = body.url, chapters = body.chapters?.takeIf { it >= 0 })
            call.respondFresh(TrackerLinkView.of(call.blocking { sync.link(user, sourceId, mangaId, body.connectionId, work) }))
        }
        delete {
            val sourceId = call.requiredQuery("sourceId")
            val mangaId = call.requiredQuery("mangaId")
            val connectionId = call.requiredQuery("connectionId")
            val user = call.session().user.id
            call.blocking { sync.unlink(user, sourceId, mangaId, connectionId) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
        get("/entry") {
            val sourceId = call.requiredQuery("sourceId")
            val mangaId = call.requiredQuery("mangaId")
            val connectionId = call.requiredQuery("connectionId")
            val user = call.session().user.id
            val response =
                call.blocking {
                    val entry = sync.entry(user, sourceId, mangaId, connectionId)?.let(TrackerEntryView::of)
                    TrackerEntryResponse(entry, sync.localChapters(user, sourceId, mangaId))
                }
            call.respondFresh(response)
        }
        // A manual edit of the linked work in the account's list; it may lower the counter.
        put("/entry") {
            val sourceId = call.requiredQuery("sourceId")
            val mangaId = call.requiredQuery("mangaId")
            val connectionId = call.requiredQuery("connectionId")
            val body = call.receiveJson<TrackerEntryView>()
            val user = call.session().user.id
            val saved = call.blocking { sync.saveEntry(user, sourceId, mangaId, connectionId, body.entry()) }
            call.respondFresh(TrackerEntryResponse(TrackerEntryView.of(saved)))
        }
        // Opening a linked library work: synchronizes the connections that ask for it, both ways.
        post("/sync") {
            val sourceId = call.requiredQuery("sourceId")
            val mangaId = call.requiredQuery("mangaId")
            val user = call.session().user.id
            call.respondFresh(
                TrackerSyncResultsView(call.blocking { sync.synchronize(user, sourceId, mangaId) }.map(TrackerSyncResultView::of)),
            )
        }
    }
}

/** One link of the work with its connection's state and triggers; editorial values as the provider gave them. */
@Serializable
private data class TrackerLinkView(
    val connectionId: String,
    val provider: String,
    val accountName: String,
    val connectionState: String,
    val sendOnRead: Boolean,
    val syncOnOpen: Boolean,
    val remoteId: String,
    val title: String,
    val url: String?,
    val chapters: Int?,
    val remoteProgress: Int?,
    val lastSyncAt: Long?,
    val lastError: String?,
    val pending: Boolean,
) {
    companion object {
        fun of(value: TrackerSyncService.LinkedWork) =
            TrackerLinkView(
                value.account.id,
                value.account.provider,
                value.account.accountName,
                value.account.state.wire,
                value.account.sendOnRead,
                value.account.syncOnOpen,
                value.link.remoteId,
                value.link.remoteTitle,
                value.link.remoteUrl,
                value.link.remoteChapters,
                value.link.remoteProgress,
                value.link.lastSyncAt,
                value.link.lastError,
                value.link.pending,
            )
    }
}

@Serializable
private data class TrackerLinksView(
    val links: List<TrackerLinkView>,
)

/** The result the user chose in the dialog. */
@Serializable
private data class TrackerLinkRequest(
    val connectionId: String,
    val remoteId: String,
    val title: String,
    val url: String? = null,
    val chapters: Int? = null,
)

/** The linked work in the account's list; dates are ISO `yyyy-MM-dd`, a null score means none. */
@Serializable
private data class TrackerEntryView(
    val status: String,
    val chaptersRead: Int,
    val score: Int? = null,
    val startDate: String? = null,
    val finishDate: String? = null,
    val totalChapters: Int? = null,
) {
    fun entry() =
        TrackerEntry(
            TrackerListStatus.fromWire(status),
            chaptersRead,
            score,
            startDate?.let(::date),
            finishDate?.let(::date),
            totalChapters,
        )

    companion object {
        fun of(value: TrackerEntry) =
            TrackerEntryView(
                value.status.wire,
                value.chaptersRead,
                value.score,
                value.startDate?.toString(),
                value.finishDate?.toString(),
                value.totalChapters,
            )

        private fun date(value: String): LocalDate =
            runCatching { LocalDate.parse(value) }.getOrElse { throw TrackerRuleViolation(TrackerRuleViolation.INVALID_ENTRY) }
    }
}

/**
 * The list entry, null when the work is not in the account's list yet; when reading it, also the
 * counter local reading gives the work ([localChapters]), which the dialog offers when the service
 * has none yet.
 */
@Serializable
private data class TrackerEntryResponse(
    val entry: TrackerEntryView?,
    val localChapters: Int? = null,
)

@Serializable
private data class TrackerSyncResultView(
    val connectionId: String,
    val outcome: String,
    val remoteProgress: Int?,
    val markedRead: Int,
    val error: String?,
) {
    companion object {
        fun of(value: TrackerSyncResult) =
            TrackerSyncResultView(value.connectionId, value.outcome, value.remoteProgress, value.markedRead, value.error)
    }
}

@Serializable
private data class TrackerSyncResultsView(
    val results: List<TrackerSyncResultView>,
)
