package app.mangahappiness.application.models

import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.NextReading

/** The user's progress in the listed chapters of one work and the next reading action. */
data class WorkProgress(
    val chapters: List<ChapterProgress>,
    val next: NextReading,
)
