package app.mangahappiness.domain.models.tracker

/** A tracker request was rejected before reaching any provider; [code] is a stable public error code. */
class TrackerRuleViolation(
    val code: String,
) : RuntimeException("Tracker rule: $code") {
    companion object {
        const val UNKNOWN_PROVIDER = "UNKNOWN_TRACKER"
        const val PROVIDER_UNAVAILABLE = "TRACKER_NOT_CONFIGURED"
        const val CONNECTION_NOT_FOUND = "TRACKER_CONNECTION_NOT_FOUND"
        const val AUTHORIZATION_EXPIRED = "TRACKER_AUTHORIZATION_EXPIRED"
        const val INVALID_QUERY = "INVALID_TRACKER_QUERY"
        const val INVALID_CONNECTION = "INVALID_TRACKER_CONNECTION"
        const val INVALID_CLIENT = "INVALID_TRACKER_CLIENT"
        const val INVALID_WORK = "INVALID_TRACKER_WORK"
        const val INVALID_LINK = "INVALID_TRACKER_LINK"
        const val LINK_NOT_FOUND = "TRACKER_LINK_NOT_FOUND"
        const val NOT_IN_LIBRARY = "TRACKER_WORK_NOT_IN_LIBRARY"
        const val INVALID_ENTRY = "INVALID_TRACKER_ENTRY"
        const val INVALID_LIBRARY_SYNC = "INVALID_TRACKER_LIBRARY_SYNC"
    }
}
