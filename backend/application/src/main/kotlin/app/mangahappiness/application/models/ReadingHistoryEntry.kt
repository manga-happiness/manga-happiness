package app.mangahappiness.application.models

import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.ReadingState

data class ReadingHistoryEntry(
    val libraryId: String,
    val title: String,
    val coverVersion: String?,
    val chapter: ChapterIdentity,
    val chapterName: String?,
    val chapterNumber: String?,
    val readAt: Long,
    val state: ReadingState,
    val position: ReadingPosition?,
    val readable: Boolean,
)
