package app.mangahappiness.application.models

import app.mangahappiness.domain.models.progress.ChapterProgress

/**
 * The outcome of a progress save: the progress now stored (null when the chapter has none) and
 * whether the save was refused because it was based on another revision.
 */
data class ProgressSave(
    val progress: ChapterProgress?,
    val conflict: Boolean = false,
    val changed: Boolean = false,
    val historyChanged: Boolean = false,
)
