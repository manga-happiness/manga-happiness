package app.mangahappiness.application.models

import app.mangahappiness.domain.models.download.DownloadJob

/** A new output created by the import pipeline for an output assigned by hand, with the job to record. */
data class RestoreAdoptedOutput(
    val job: DownloadJob,
    val adopted: AdoptedChapter,
)
