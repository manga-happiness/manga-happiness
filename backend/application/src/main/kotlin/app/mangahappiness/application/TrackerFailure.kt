package app.mangahappiness.application

/**
 * A provider answered with a typed failure. [code] is a stable public code; [retryable] says a later
 * attempt may succeed (service down, rate limit); [retryAfterSeconds] comes from the provider when
 * it gave one. Provider messages and credentials are never carried here.
 */
class TrackerFailure(
    val code: String,
    val retryable: Boolean = false,
    val retryAfterSeconds: Long? = null,
) : RuntimeException("Tracker: $code") {
    companion object {
        /** The credential was refused or expired; the user must authenticate again. */
        const val AUTHENTICATION_REQUIRED = "TRACKER_AUTHENTICATION_REQUIRED"

        /** The authorization code or the submitted credentials were refused. */
        const val INVALID_CREDENTIALS = "TRACKER_INVALID_CREDENTIALS"
        const val UNAVAILABLE = "TRACKER_UNAVAILABLE"
        const val RATE_LIMITED = "TRACKER_RATE_LIMITED"

        /** The provider refused the request itself (unknown work, invalid value). */
        const val REJECTED = "TRACKER_REJECTED"
    }
}
