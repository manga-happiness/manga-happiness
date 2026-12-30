package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.JobStatus

/** User intent and worker progress use the same checked transition rules. */
object DownloadBusinessService {
    fun chaptersForDownload(
        manga: Manga,
        chapters: List<Chapter>,
    ): List<Chapter> {
        require(chapters.isNotEmpty()) { "Select at least one chapter" }
        require(chapters.all { it.reference.sourceId == manga.reference.sourceId && it.mangaId == manga.reference.id }) {
            "Chapter does not belong to the selected manga"
        }
        return chapters.distinctBy { it.reference.id }
    }

    fun hasActiveDuplicate(
        job: DownloadJob,
        jobs: List<DownloadJob>,
    ): Boolean =
        jobs.any {
            it.id != job.id && !it.status.terminal && it.sourceId == job.sourceId &&
                it.mangaId == job.mangaId && it.chapterId == job.chapterId
        }

    fun retry(
        job: DownloadJob,
        now: Long,
    ): DownloadJob =
        transition(job, JobStatus.QUEUED, now).copy(
            operationId = null,
            failures = 0,
            nextAttemptAt = 0,
            interventionId = null,
            errorCode = null,
        )

    private val transitions =
        mapOf(
            JobStatus.QUEUED to setOf(JobStatus.FETCHING_PAGES, JobStatus.DOWNLOADING, JobStatus.PAUSED, JobStatus.CANCELLED),
            JobStatus.FETCHING_PAGES to
                setOf(
                    JobStatus.DOWNLOADING,
                    JobStatus.WAITING_FOR_HUMAN,
                    JobStatus.QUEUED,
                    JobStatus.PAUSED,
                    JobStatus.CANCELLED,
                    JobStatus.FAILED,
                ),
            JobStatus.DOWNLOADING to
                setOf(
                    JobStatus.PROCESSING,
                    JobStatus.WAITING_FOR_HUMAN,
                    JobStatus.QUEUED,
                    JobStatus.PAUSED,
                    JobStatus.CANCELLED,
                    JobStatus.FAILED,
                ),
            JobStatus.WAITING_FOR_HUMAN to
                setOf(
                    JobStatus.FETCHING_PAGES,
                    JobStatus.DOWNLOADING,
                    JobStatus.QUEUED,
                    JobStatus.PAUSED,
                    JobStatus.CANCELLED,
                    JobStatus.FAILED,
                ),
            JobStatus.PAUSED to setOf(JobStatus.QUEUED, JobStatus.CANCELLED),
            JobStatus.PROCESSING to
                setOf(
                    JobStatus.QUEUED,
                    JobStatus.COMPLETED,
                    JobStatus.COMPLETED_WITH_WARNING,
                    JobStatus.PAUSED,
                    JobStatus.CANCELLED,
                    JobStatus.FAILED,
                ),
            JobStatus.FAILED to setOf(JobStatus.QUEUED, JobStatus.CANCELLED),
        )

    fun transition(
        job: DownloadJob,
        target: JobStatus,
        now: Long,
    ): DownloadJob {
        require(target == job.status || target in transitions[job.status].orEmpty()) {
            "Invalid download transition: ${job.status} -> $target"
        }
        return job.copy(status = target, updatedAt = now)
    }

    fun bulkTransition(
        job: DownloadJob,
        target: JobStatus,
        now: Long,
    ): DownloadJob? {
        require(target in setOf(JobStatus.PAUSED, JobStatus.QUEUED, JobStatus.CANCELLED))
        if (job.status.terminal || job.status == target || (target == JobStatus.QUEUED && job.status != JobStatus.PAUSED)) return null
        return if (target == JobStatus.QUEUED) resume(job, now).copy(interventionId = null) else transition(job, target, now)
    }

    /** A paused [job] back in the queue; one that waits for its site goes on waiting, with the reason. */
    fun resume(
        job: DownloadJob,
        now: Long,
    ): DownloadJob =
        transition(job, JobStatus.QUEUED, now).copy(
            errorCode = job.errorCode.takeIf { DownloadRetryBusinessService.waitsForSite(job, now) },
        )
}
