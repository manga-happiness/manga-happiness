package app.mangahappiness.application.models

import app.mangahappiness.domain.models.download.DownloadedChapter

/** A downloaded chapter as registered, and the one it replaced, whose output is recorded for removal. */
data class DownloadRegistration(
    val chapter: DownloadedChapter,
    val replaced: DownloadedChapter? = null,
)
