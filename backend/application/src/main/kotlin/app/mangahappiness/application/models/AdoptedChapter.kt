package app.mangahappiness.application.models

import app.mangahappiness.domain.models.download.DownloadPage

/** A promoted output and the pages it was built from, one per received image. */
data class AdoptedChapter(
    val pages: List<DownloadPage>,
    val output: ChapterOutput,
)
