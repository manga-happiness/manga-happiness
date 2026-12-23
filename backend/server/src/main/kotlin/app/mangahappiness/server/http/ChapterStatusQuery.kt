package app.mangahappiness.server.http

import app.mangahappiness.application.models.StatusFilter
import app.mangahappiness.domain.models.progress.ChapterStatus
import io.ktor.server.application.ApplicationCall

/** The status filter of the signed-in user named by [values], the `statuses` of the query by default; none selected is no filter. */
internal fun ApplicationCall.chapterStatusFilter(values: List<String> = queryList("statuses")): StatusFilter? {
    if (values.isEmpty()) return null
    val statuses =
        values.mapTo(mutableSetOf()) { value ->
            ChapterStatus.entries.firstOrNull { it.name.lowercase() == value } ?: throw InvalidRequest()
        }
    return StatusFilter(session().user.id, statuses)
}
