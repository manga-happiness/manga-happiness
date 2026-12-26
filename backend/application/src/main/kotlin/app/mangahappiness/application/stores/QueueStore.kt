package app.mangahappiness.application.stores

import app.mangahappiness.application.models.ChapterOutput
import app.mangahappiness.application.models.JobHistory
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.QueueEvent
import app.mangahappiness.domain.models.download.QueueSnapshot
import app.mangahappiness.domain.models.library.LibraryAdmission
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.domain.models.source.session.SourceSession

interface QueueStore {
    fun jobs(): List<DownloadJob>

    fun job(id: String): DownloadJob?

    fun pages(jobId: String): List<DownloadPage>

    fun submit(job: DownloadJob): DownloadJob

    fun submit(
        job: DownloadJob,
        libraryAdmission: LibraryAdmission?,
    ): DownloadJob = submit(job)

    fun admitReadahead(
        jobs: List<DownloadJob>,
        libraryAdmission: LibraryAdmission,
    ): List<DownloadJob>

    fun updateJob(job: DownloadJob): Boolean

    fun changeUnfinished(
        target: JobStatus,
        at: Long,
    ): List<DownloadJob>

    fun retryJob(job: DownloadJob): Boolean

    fun replacePages(
        jobId: String,
        pages: List<DownloadPage>,
    )

    fun updatePage(page: DownloadPage)

    fun admitPage(
        page: DownloadPage,
        jobRevision: Long,
    ): Boolean

    fun finishPage(
        page: DownloadPage,
        operationId: String,
    ): Boolean

    /**
     * Moves processing job [job] (with its new state, `COMPLETED` or `COMPLETED_WITH_WARNING`) to
     * completion and registers its downloaded chapter from [output] in the same transaction,
     * replacing the chapter's previous one, whose output is recorded for removal. False when the job
     * changed meanwhile.
     */
    fun complete(
        job: DownloadJob,
        output: ChapterOutput,
    ): Boolean

    /** The jobs that are not finished, oldest admission first. */
    fun unfinished(): List<DownloadJob>

    /**
     * The paused and finished jobs that still hold a source operation or a page in flight, oldest
     * admission first: the ones whose work the coordinator still has to release.
     */
    fun settledHoldingWork(): List<DownloadJob>

    /**
     * Returns the pages in flight of job [jobId] to pending, without operation or lease, when the
     * job is paused or finished; the pages of a job still in the queue stay as they are.
     */
    fun releaseInFlightPages(jobId: String)

    /** Whether a failed job of [sourceId] ended with [errorCode]. */
    fun hasFailure(
        sourceId: String,
        errorCode: String,
    ): Boolean

    /**
     * Page [page] (from 1) of [size] jobs, with [orderUnfinished] applied to the unfiltered queue.
     * Terminals follow in completion order. [filter] must preserve the order of its input.
     */
    fun history(
        page: Int,
        size: Int,
        origin: JobOrigin?,
        orderUnfinished: (QueueSnapshot) -> List<DownloadJob>,
        filter: ((List<DownloadJob>) -> List<DownloadJob>)?,
    ): JobHistory

    /**
     * Deletes finished job [id] with its pages and attempts; its downloaded chapter stays. Throws
     * `QueueFailure` `JOB_NOT_FOUND`, `INVALID_STATE` (not finished) or `JOB_CLEANUP_PENDING` (an
     * uninstallation still has to clean it).
     */
    fun deleteJob(id: String)

    /**
     * Replaces failed or cancelled [previous] (at its revision) with [replacement], admitted like a
     * submission, in one transaction: the previous job is deleted only when the replacement is
     * admitted. An active job of the same chapter is returned and nothing is deleted. Throws
     * `QueueFailure` like [submit] and [deleteJob], or `STALE_JOB` when [previous] changed.
     */
    fun redo(
        previous: DownloadJob,
        replacement: DownloadJob,
    ): DownloadJob

    /** Deletes every finished job that no uninstallation still has to clean; returns how many. */
    fun clearHistory(): Int

    fun events(after: Long = 0): List<QueueEvent>

    fun cursor(): Long

    fun downloadedCursor(): Long

    /** The unfinished jobs with their pages and the event cursor. */
    fun snapshot(): QueueSnapshot

    fun saveSession(session: SourceSession)

    fun sessions(): List<SourceSession>

    /**
     * The runner no longer holds the sessions outside [running]: nothing delivers their pages, and the next process
     * numbers their snapshots from 1 again.
     */
    fun endSessions(running: Set<String>)

    fun saveIntervention(intervention: Intervention)

    fun interventions(includeDismissed: Boolean = true): List<Intervention>

    fun dismissFinishedInterventions()
}
