package app.mangahappiness.application.models

/**
 * A library work whose latest chapter check failed and that was not updated since. [retryable] is
 * whether it can be checked now: linked to a source and not being removed.
 */
data class PendingUpdateError(
    val work: LibraryCandidate,
    val code: String,
    val httpStatus: Int?,
    val failedAt: Long,
    val retryable: Boolean,
)
