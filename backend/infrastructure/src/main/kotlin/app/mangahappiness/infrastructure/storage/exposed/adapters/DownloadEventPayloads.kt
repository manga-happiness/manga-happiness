package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.domain.models.download.DownloadJob

/**
 * The payload of a download webhook event: the job data its templates render, as it was when the
 * event happened, so the event is delivered (and resent) the same after the job leaves the history.
 */
internal object DownloadEventPayloads {
    fun of(job: DownloadJob): Map<String, Any?> =
        linkedMapOf(
            "jobId" to job.id,
            "status" to job.status.name,
            "origin" to job.origin.name,
            "sourceId" to job.sourceId,
            "mangaId" to job.mangaId,
            "chapterId" to job.chapterId,
            "mangaTitle" to job.mangaTitle,
            "chapterName" to job.chapterName,
            "chapterNumber" to job.chapterNumber,
            "errorCode" to job.errorCode,
            "libraryId" to job.libraryId,
        )
}
