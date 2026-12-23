package app.mangahappiness.server.routes.library

import app.mangahappiness.application.models.UpdateErrorFilter
import app.mangahappiness.application.models.UpdateErrorPage
import app.mangahappiness.application.models.UpdateErrorWork
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.chapterStatusFilter
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.queryBoolean
import app.mangahappiness.server.http.queryInt
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.payloads.CheckRunView
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable

/**
 * The "Erros na atualização da biblioteca" page for curators and administrators: the works whose
 * latest chapter check failed, a new attempt for them and the cleanup of the list. The bulk actions
 * take the filters of the page, not its works, because the page loads them little by little.
 */
fun Route.libraryUpdateErrorRoutes() {
    val library = application.components.library
    val errors = library.updateErrors

    get("/api/library/update-errors") {
        val filter = UpdateErrorFilter(call.chapterStatusFilter(), call.queryBoolean("hideNsfw", false))
        val cursor = call.query("cursor")
        val limit = call.queryInt("limit", 50)
        call.respondFresh(
            call.blocking { UpdateErrorPageView.of(errors.page(filter, cursor, limit), library.chapterChecks.running() != null) },
        )
    }
    get("/api/library/update-errors/count") {
        call.respondFresh(UpdateErrorCountView(call.blocking { errors.count() }))
    }
    post("/api/library/update-errors/retry") {
        val body = call.receiveJson<RetryBody>()
        val filter = call.filter(body.statuses, body.hideNsfw)
        call.respondJson(CheckRunView.of(call.blocking { errors.retry(filter, body.libraryId) }), cacheControl = CacheControls.NO_STORE)
    }
    post("/api/library/update-errors/clear") {
        val body = call.receiveJson<ClearBody>()
        val filter = call.filter(body.statuses, body.hideNsfw)
        call.respondJson(ClearedView(call.blocking { errors.clear(filter, body.asOf) }), cacheControl = CacheControls.NO_STORE)
    }
}

private fun ApplicationCall.filter(
    statuses: List<String>,
    hideNsfw: Boolean,
) = UpdateErrorFilter(chapterStatusFilter(statuses), hideNsfw)

@Serializable
private data class RetryBody(
    val libraryId: String? = null,
    val statuses: List<String> = emptyList(),
    val hideNsfw: Boolean = false,
)

@Serializable
private data class ClearBody(
    val asOf: Long,
    val statuses: List<String> = emptyList(),
    val hideNsfw: Boolean = false,
)

@Serializable
private data class ClearedView(
    val cleared: Int,
)

@Serializable
private data class UpdateErrorCountView(
    val total: Int,
)

@Serializable
private data class UpdateErrorGroupView(
    val code: String,
    val httpStatus: Int?,
    val count: Int,
)

@Serializable
private data class UpdateErrorView(
    val libraryId: String,
    val title: String,
    val sourceId: String,
    val coverUrl: String?,
    val code: String,
    val httpStatus: Int?,
    val failedAt: Long,
    val retryable: Boolean,
) {
    companion object {
        fun of(value: UpdateErrorWork) =
            UpdateErrorView(
                value.error.work.libraryId,
                value.error.work.title,
                value.error.work.sourceId,
                value.coverUrl,
                value.error.code,
                value.error.httpStatus,
                value.error.failedAt,
                value.error.retryable,
            )
    }
}

@Serializable
private data class UpdateErrorPageView(
    val groups: List<UpdateErrorGroupView>,
    val total: Int,
    val hiddenNsfw: Int,
    val running: Boolean,
    val asOf: Long,
    val items: List<UpdateErrorView>,
    val next: String?,
) {
    companion object {
        fun of(
            value: UpdateErrorPage,
            running: Boolean,
        ) = UpdateErrorPageView(
            value.groups.map { UpdateErrorGroupView(it.code, it.httpStatus, it.count) },
            value.total,
            value.hiddenNsfw,
            running,
            value.asOf,
            value.items.map(UpdateErrorView::of),
            value.next,
        )
    }
}
