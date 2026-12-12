package app.mangahappiness.application.models

import app.mangahappiness.domain.models.progress.ChapterStatus

data class StatusFilter(
    val userId: String,
    val selected: Set<ChapterStatus>,
) {
    fun matches(statuses: Set<ChapterStatus>): Boolean = selected.any(statuses::contains)
}
