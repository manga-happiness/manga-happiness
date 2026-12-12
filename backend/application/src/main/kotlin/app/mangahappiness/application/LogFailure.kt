package app.mangahappiness.application

/** Typed failures of the log screen; [code] is a stable public code. */
class LogFailure(
    val code: String,
) : RuntimeException("Logs: $code") {
    companion object {
        const val FILTER_INVALID = "LOG_FILTER_INVALID"
        const val SETTINGS_INVALID = "LOG_SETTINGS_INVALID"
    }
}
