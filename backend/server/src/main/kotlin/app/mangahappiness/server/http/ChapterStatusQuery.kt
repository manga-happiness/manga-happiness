package app.mangahappiness.server.http

import app.mangahappiness.application.models.StatusFilter
import app.mangahappiness.domain.models.progress.ChapterStatus
import io.ktor.server.application.ApplicationCall

internal fun ApplicationCall.chapterStatusFilter(): StatusFilter? {
    val values = queryList("statuses")
    if (values.isEmpty()) return null
    val statuses =
        values.mapTo(mutableSetOf()) { value ->
            ChapterStatus.entries.firstOrNull { it.name.lowercase() == value } ?: throw InvalidRequest()
        }
    return StatusFilter(session().user.id, statuses)
}
