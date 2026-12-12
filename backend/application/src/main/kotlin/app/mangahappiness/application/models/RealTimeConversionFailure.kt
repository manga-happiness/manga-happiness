package app.mangahappiness.application.models

/** A save of the real-time conversion settings was refused; nothing changed. [code] is a stable public code. */
class RealTimeConversionFailure(
    val code: String,
) : IllegalStateException(code) {
    companion object {
        /** The list changed since the revision the save expected. */
        const val STALE_REVISION = "REAL_TIME_CONVERSION_STALE_REVISION"

        /** A rule id that is not in the saved list, or appears twice. */
        const val UNKNOWN_RULE = "REAL_TIME_CONVERSION_UNKNOWN_RULE"
    }
}
