package app.mangahappiness.domain.models.runner

import java.net.URI
import java.net.URISyntaxException

/**
 * Every runner tunable edited on the "Runner" tab of "Configurações do servidor". The launch
 * command is never one of them.
 *
 * - [idleMinutes]: minutes without use before the runner stops; 0 disables the idle stop.
 * - [recycleMegabytes]: resident memory above which an idle runner restarts; null disables it.
 * - [workers]: worker threads requested; the runner uses at most the processors available, and a
 *   saved value above them is kept and applied as the maximum.
 * - [solverIdleMinutes]: minutes without resolution before a solver process stops.
 * - [flareSolverrUrl]: FlareSolverr address (http or https, no credentials); null disables it.
 * - [flareSolverrTimeoutSeconds]: longest FlareSolverr resolution.
 * - [imageOverflowEnabled], [imageOverflowQuotaMegabytes], [stalledClientSeconds]: the image
 *   buffer of reader operations; new operations use the current values.
 * - [updatePolicy]: how runner releases are followed.
 * - [onlineImagesPerReading]: online images a reader transfers at the same time; chapters opened
 *   afterwards use the current value.
 */
data class RunnerSettings(
    val idleMinutes: Int = DEFAULT_IDLE_MINUTES,
    val recycleMegabytes: Int? = null,
    val workers: Int = DEFAULT_WORKERS,
    val solverIdleMinutes: Int = DEFAULT_SOLVER_IDLE_MINUTES,
    val flareSolverrUrl: String? = null,
    val flareSolverrTimeoutSeconds: Int = DEFAULT_FLARESOLVERR_TIMEOUT_SECONDS,
    val imageOverflowEnabled: Boolean = true,
    val imageOverflowQuotaMegabytes: Int = DEFAULT_OVERFLOW_QUOTA_MEGABYTES,
    val stalledClientSeconds: Int = DEFAULT_STALLED_CLIENT_SECONDS,
    val updatePolicy: RunnerUpdatePolicy = RunnerUpdatePolicy.NOTIFY,
    val onlineImagesPerReading: Int = DEFAULT_ONLINE_IMAGES_PER_READING,
) {
    init {
        rule(idleMinutes in 0..MAX_IDLE_MINUTES, RunnerRuleViolation.INVALID_IDLE)
        rule(recycleMegabytes == null || recycleMegabytes in MIN_RECYCLE_MEGABYTES..MAX_MEGABYTES, RunnerRuleViolation.INVALID_RECYCLE)
        rule(workers in 1..MAX_WORKERS, RunnerRuleViolation.INVALID_WORKERS)
        rule(solverIdleMinutes in 1..MAX_IDLE_MINUTES, RunnerRuleViolation.INVALID_SOLVER_IDLE)
        rule(flareSolverrUrl == null || validUrl(flareSolverrUrl), RunnerRuleViolation.INVALID_FLARESOLVERR_URL)
        rule(
            flareSolverrTimeoutSeconds in MIN_FLARESOLVERR_TIMEOUT_SECONDS..MAX_FLARESOLVERR_TIMEOUT_SECONDS,
            RunnerRuleViolation.INVALID_FLARESOLVERR_TIMEOUT,
        )
        rule(imageOverflowQuotaMegabytes in MIN_OVERFLOW_QUOTA_MEGABYTES..MAX_MEGABYTES, RunnerRuleViolation.INVALID_OVERFLOW_QUOTA)
        rule(stalledClientSeconds in MIN_STALLED_CLIENT_SECONDS..MAX_STALLED_CLIENT_SECONDS, RunnerRuleViolation.INVALID_STALLED_CLIENT)
        rule(onlineImagesPerReading in 1..MAX_ONLINE_IMAGES_PER_READING, RunnerRuleViolation.INVALID_ONLINE_IMAGES)
    }

    /** Workers actually used with [availableProcessors]: the saved value clamped to 1..available. */
    fun workersInUse(availableProcessors: Int): Int = workers.coerceIn(1, availableProcessors.coerceAtLeast(1))

    /**
     * Checks a save against the processors available now: a new value above them is refused, but
     * [previous] (the value already saved, perhaps on a larger host) is kept as it is.
     */
    fun checkWorkers(
        availableProcessors: Int,
        previous: Int,
    ) {
        rule(workers <= availableProcessors.coerceAtLeast(1) || workers == previous, RunnerRuleViolation.WORKERS_ABOVE_MAX)
    }

    companion object {
        const val DEFAULT_IDLE_MINUTES = 10
        const val DEFAULT_WORKERS = 2
        const val DEFAULT_SOLVER_IDLE_MINUTES = 5
        const val DEFAULT_FLARESOLVERR_TIMEOUT_SECONDS = 60
        const val DEFAULT_OVERFLOW_QUOTA_MEGABYTES = 512
        const val DEFAULT_STALLED_CLIENT_SECONDS = 60
        const val DEFAULT_ONLINE_IMAGES_PER_READING = 4
        const val MAX_ONLINE_IMAGES_PER_READING = 10
        const val MAX_IDLE_MINUTES = 1440
        const val MIN_RECYCLE_MEGABYTES = 128
        const val MAX_MEGABYTES = 65536
        const val MAX_WORKERS = 256
        const val MIN_FLARESOLVERR_TIMEOUT_SECONDS = 10
        const val MAX_FLARESOLVERR_TIMEOUT_SECONDS = 600
        const val MIN_OVERFLOW_QUOTA_MEGABYTES = 16
        const val MIN_STALLED_CLIENT_SECONDS = 10
        const val MAX_STALLED_CLIENT_SECONDS = 3600
        const val MAX_URL_LENGTH = 2048

        private fun rule(
            valid: Boolean,
            code: String,
        ) {
            if (!valid) throw RunnerRuleViolation(code)
        }

        /** An absolute http(s) address with a host, without credentials, fragment or control characters. */
        private fun validUrl(value: String): Boolean {
            if (value.isEmpty() || value.length > MAX_URL_LENGTH || value.any { it.isWhitespace() || it.isISOControl() }) return false
            val uri =
                try {
                    URI(value)
                } catch (_: URISyntaxException) {
                    return false
                }
            return uri.scheme?.lowercase() in setOf("http", "https") &&
                !uri.host.isNullOrEmpty() &&
                uri.rawUserInfo == null &&
                uri.rawFragment == null
        }
    }
}
