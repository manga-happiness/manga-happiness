package app.mangahappiness.application

/** A runner release action failed; [code] is stable and public, never upstream or file details. */
class RunnerReleaseFailure(
    val code: String,
    /** Epoch milliseconds before which the origin must not be asked again, for [RATE_LIMITED]. */
    val retryAt: Long? = null,
) : RuntimeException("Runner release failure: $code") {
    companion object {
        /** A development launch command replaces the runner; releases are not used. */
        const val DEVELOPMENT = "RUNNER_RELEASES_DEVELOPMENT"

        /** This build names no release origin. */
        const val NOT_CONFIGURED = "RUNNER_RELEASES_NOT_CONFIGURED"

        /** The image carries no release public key, so nothing could be verified. */
        const val KEY_MISSING = "RUNNER_RELEASE_KEY_MISSING"
        const val NOT_FOUND = "RUNNER_RELEASE_NOT_FOUND"
        const val NOT_ELIGIBLE = "RUNNER_RELEASE_NOT_ELIGIBLE"
        const val INVALID_SIGNATURE = "RUNNER_RELEASE_INVALID_SIGNATURE"
        const val INVALID_HASH = "RUNNER_RELEASE_INVALID_HASH"
        const val INVALID_MANIFEST = "RUNNER_RELEASE_INVALID_MANIFEST"
        const val INVALID_ARCHIVE = "RUNNER_RELEASE_INVALID_ARCHIVE"
        const val REDIRECT_REFUSED = "RUNNER_RELEASE_REDIRECT_REFUSED"
        const val ORIGIN_UNAVAILABLE = "RUNNER_RELEASE_ORIGIN_UNAVAILABLE"
        const val RATE_LIMITED = "RUNNER_RELEASE_RATE_LIMITED"
        const val NO_PREVIOUS = "RUNNER_NO_PREVIOUS_RELEASE"
        const val BUSY = "RUNNER_RELEASE_BUSY"
    }
}
