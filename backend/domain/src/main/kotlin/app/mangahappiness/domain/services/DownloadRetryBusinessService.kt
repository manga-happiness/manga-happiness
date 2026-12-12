package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadJobTransition
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus

object DownloadRetryBusinessService {
    private const val MAX_FAILURES = 3
    private const val INFRASTRUCTURE_DELAY_MS = 1000L
    private val infrastructureErrors = setOf("RUNTIME_UNAVAILABLE", "CAPACITY_EXCEEDED")
    private val refreshErrors = setOf("OPERATION_RESULT_EXPIRED", "STALE_SESSION")

    fun afterMetadataFailure(
        job: DownloadJob,
        code: String,
        retryable: Boolean,
        now: Long,
    ): DownloadJobTransition {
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
    ): DownloadPage {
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
    ): DownloadJobTransition? =
        when {
            page.status == PageStatus.FAILED -> {
                DownloadJobTransition(job.copy(errorCode = page.errorCode), JobStatus.FAILED)
            }

            page.errorCode in refreshErrors -> {
                DownloadJobTransition(job.copy(operationId = null, refreshPages = true, errorCode = page.errorCode), JobStatus.QUEUED)
            }

            job.status == JobStatus.WAITING_FOR_HUMAN && job.operationId == null -> {
                DownloadJobTransition(job.copy(interventionId = null), JobStatus.QUEUED)
            }

            else -> {
                null
            }
        }

    private fun backoff(failures: Int): Long = 1000L shl failures.coerceIn(0, 6)
}
