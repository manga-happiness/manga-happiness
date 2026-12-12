package app.mangahappiness.application.models

import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ChapterStatus

data class WorkChapterStatuses(
    val work: Set<ChapterStatus>,
    val chapters: Map<ChapterIdentity, Set<ChapterStatus>>,
)
