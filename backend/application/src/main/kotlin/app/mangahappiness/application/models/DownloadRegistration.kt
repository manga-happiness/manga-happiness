package app.mangahappiness.application.models

import app.mangahappiness.domain.models.download.DownloadedChapter

/**
 * A downloaded chapter as registered, and those it replaced, whose outputs are recorded for removal:
 * the one of its number in the work and, when that is another, the one of its key or identity.
 */
data class DownloadRegistration(
    val chapter: DownloadedChapter,
    val replaced: List<DownloadedChapter> = emptyList(),
)
