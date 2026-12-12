package app.mangahappiness.server.routes.reader

import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.server.http.ApiError
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import app.mangahappiness.server.payloads.ReadingHistoryEntryView
import app.mangahappiness.server.payloads.ReadingHistoryPageView
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get

fun Route.readingHistoryRoutes() {
    val history = application.components.reading.history

    get("/api/me/reading-history") {
        val user = call.session().user.id
        val cursor = call.request.queryParameters["cursor"]
        val rawLimit = call.request.queryParameters["limit"]
        val limit = if (rawLimit == null) 30 else rawLimit.toIntOrNull()
        if (limit == null || limit !in 1..100) return@get invalidHistoryRequest(call)
        val page =
            try {
                call.blocking { history.page(user, cursor, limit) }
            } catch (_: IllegalArgumentException) {
                return@get invalidHistoryRequest(call)
            }
        call.respondFresh(ReadingHistoryPageView(page.entries.map(ReadingHistoryEntryView::of), page.nextCursor))
    }

    delete("/api/me/reading-history/{libraryId}") {
        val user = call.session().user.id
        val id = call.parameters["libraryId"]
        if (id.isNullOrBlank() || id.length > ChapterIdentity.MAX_ID) return@delete invalidHistoryRequest(call)
        call.blocking { history.remove(user, id) }
        call.respondNoContent(CacheControls.NO_STORE)
    }

    delete("/api/me/reading-history") {
        val user = call.session().user.id
        call.blocking { history.clear(user) }
        call.respondNoContent(CacheControls.NO_STORE)
    }
}

private suspend fun invalidHistoryRequest(call: ApplicationCall) =
    ApiErrors.respond(call, HttpStatusCode.BadRequest, ApiError("INVALID_READING_HISTORY_REQUEST"), CacheControls.NO_STORE)
