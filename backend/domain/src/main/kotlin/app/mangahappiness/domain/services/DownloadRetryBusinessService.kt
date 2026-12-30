package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadJobTransition
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus

object DownloadRetryBusinessService {
    /** The site makes its visitors wait; trying before it allows only makes the wait longer. */
    const val SOURCE_LIMITED = "SOURCE_LIMITED"
    private const val MAX_FAILURES = 3
    private const val INFRASTRUCTURE_DELAY_MS = 1000L
    private val infrastructureErrors = setOf("RUNTIME_UNAVAILABLE", "CAPACITY_EXCEEDED")
    private val refreshErrors = setOf("OPERATION_RESULT_EXPIRED", "STALE_SESSION")

    /** Whether [job] is queued only until the time its site imposed. */
    fun waitsForSite(
        job: DownloadJob,
        now: Long,
    ): Boolean = (siteWait(job) ?: 0) > now

    /** Until when the site of [job] makes it wait, if that is what it waits for (epoch milliseconds). */
    fun siteWait(job: DownloadJob): Long? =
        job.nextAttemptAt.takeIf {
            it > 0 && job.errorCode == SOURCE_LIMITED && job.status in setOf(JobStatus.QUEUED, JobStatus.PAUSED)
        }

    /** [pausedUntil] is when the site accepts another attempt, for [SOURCE_LIMITED]. */
    fun afterMetadataFailure(
        job: DownloadJob,
        code: String,
        retryable: Boolean,
        now: Long,
        pausedUntil: Long? = null,
    ): DownloadJobTransition {
        if (code == SOURCE_LIMITED) return afterSiteWait(job, pausedUntil, now)
        if (code in infrastructureErrors) {
            val capacityExceeded = code == "CAPACITY_EXCEEDED"
            return DownloadJobTransition(
                job.copy(
                    errorCode = code,
                    nextAttemptAt = now + INFRASTRUCTURE_DELAY_MS,
                    operationId = if (capacityExceeded) null else job.operationId,
                ),
                if (capacityExceeded) JobStatus.QUEUED else job.status,
            )
        }
        val failures = job.failures + 1
        val retry = (retryable || code == "OPERATION_NOT_FOUND") && failures < MAX_FAILURES
        return DownloadJobTransition(
            job.copy(failures = failures, errorCode = code, operationId = null, nextAttemptAt = now + backoff(failures)),
            if (retry) JobStatus.QUEUED else JobStatus.FAILED,
        )
    }

    fun afterPageFailure(
        page: DownloadPage,
        code: String,
        retryable: Boolean,
        now: Long,
        pausedUntil: Long? = null,
    ): DownloadPage {
        if (code == SOURCE_LIMITED) {
            // The wait spends an attempt of the chapter, not of each of the pages that met it.
            return page.copy(
                status = if (pausedUntil == null) PageStatus.FAILED else PageStatus.PENDING,
                operationId = null,
                leaseOwner = null,
                leaseExpiresAt = null,
                nextAttemptAt = pausedUntil ?: 0,
                errorCode = code,
            )
        }
        val infrastructure = code in infrastructureErrors
        val attempts = page.attempts + if (infrastructure) 0 else 1
        val canRetry = retryable || code in refreshErrors || code in setOf("OPERATION_NOT_FOUND", "STREAM_NOT_REPLAYABLE")
        val retry = infrastructure || (canRetry && attempts < MAX_FAILURES)
        return page.copy(
            status = if (retry) PageStatus.PENDING else PageStatus.FAILED,
            attempts = attempts,
            operationId = if (code == "RUNTIME_UNAVAILABLE") page.operationId else null,
            leaseOwner = null,
            leaseExpiresAt = null,
            nextAttemptAt = now + if (infrastructure) INFRASTRUCTURE_DELAY_MS else backoff(attempts),
            errorCode = code,
        )
    }

    fun jobAfterPageFailure(
        job: DownloadJob,
        page: DownloadPage,
        now: Long,
    ): DownloadJobTransition? =
        when {
            page.status == PageStatus.FAILED -> {
                // A new attempt of a person opens the chapter again when its pages can no longer be fetched as they are.
                val refresh = job.refreshPages || page.errorCode in refreshErrors
                DownloadJobTransition(job.copy(errorCode = page.errorCode, refreshPages = refresh), JobStatus.FAILED)
            }

            page.errorCode == SOURCE_LIMITED -> {
                // The references of the pages do not outlive the wait.
                afterSiteWait(job.copy(refreshPages = true), page.nextAttemptAt, now)
            }

            page.errorCode in refreshErrors -> {
                afterLostReferences(job, page.errorCode, now)
            }

            job.status == JobStatus.WAITING_FOR_HUMAN && job.operationId == null -> {
                DownloadJobTransition(job.copy(interventionId = null), JobStatus.QUEUED)
            }

            else -> {
                null
            }
        }

    /**
     * Queued again to open the chapter once more, because its pages can no longer be fetched as they were resolved. Each
     * time spends an attempt of the chapter, whatever each page still has: a site may ask for a check every time a
     * chapter opens and make a visitor who opens too many wait for hours.
     */
    private fun afterLostReferences(
        job: DownloadJob,
        code: String?,
        now: Long,
    ): DownloadJobTransition {
        if (job.refreshPages) {
            // Another page of the same attempt: the chapter already opens again.
            val kept = if (waitsForSite(job, now)) job.errorCode else code
            return DownloadJobTransition(job.copy(operationId = null, errorCode = kept), JobStatus.QUEUED)
        }
        val failures = job.failures + 1
        return DownloadJobTransition(
            job.copy(
                failures = failures,
                errorCode = code,
                operationId = null,
                refreshPages = true,
                nextAttemptAt = now + backoff(failures),
            ),
            if (failures < MAX_FAILURES) JobStatus.QUEUED else JobStatus.FAILED,
        )
    }

    /** Queued again for when the site accepts it, up to the usual attempts; without that time there is nothing to wait for. */
    private fun afterSiteWait(
        job: DownloadJob,
        pausedUntil: Long?,
        now: Long,
    ): DownloadJobTransition {
        if (pausedUntil != null && waitsForSite(job, now)) {
            // Another page of the same attempt met the same wait.
            return DownloadJobTransition(job.copy(nextAttemptAt = maxOf(job.nextAttemptAt, pausedUntil)), JobStatus.QUEUED)
        }
        val failures = job.failures + 1
        val postponed = pausedUntil != null && failures < MAX_FAILURES
        return DownloadJobTransition(
            job.copy(
                failures = failures,
                errorCode = SOURCE_LIMITED,
                operationId = null,
                interventionId = null,
                nextAttemptAt = if (postponed) maxOf(pausedUntil, now + backoff(failures)) else 0,
            ),
            if (postponed) JobStatus.QUEUED else JobStatus.FAILED,
        )
    }

    private fun backoff(failures: Int): Long = 1000L shl failures.coerceIn(0, 6)
}
