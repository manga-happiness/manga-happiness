package app.mangahappiness.application.models

import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage

data class Admissions(
    val chapters: List<DownloadJob>,
    val pages: List<DownloadPage>,
    val existingOperations: Set<String> = emptySet(),
)
