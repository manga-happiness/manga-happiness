package app.mangahappiness.application.models

import app.mangahappiness.domain.models.progress.ChapterIdentity

data class HistoryRecord(
    val libraryId: String,
    val chapter: ChapterIdentity,
    val chapterName: String?,
    val chapterNumber: String?,
    val readAt: Long,
)
