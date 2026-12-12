package app.mangahappiness.application.models

import app.mangahappiness.domain.models.progress.ChapterStatus

data class ChapterUpdate(
    val libraryId: String,
    val workTitle: String,
    val sourceId: String,
    val mangaId: String,
    val bindingRevision: Long?,
    val availableAtSource: Boolean,
    val chapterKey: String,
    val chapterId: String,
    val chapterName: String,
    val discoveredAt: Long,
    val downloadState: UpdateDownloadState,
    val statuses: Set<ChapterStatus>,
    val coverUrl: String? = null,
)
