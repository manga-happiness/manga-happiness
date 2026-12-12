package app.mangahappiness.domain.models.runner

/** A runner setting was rejected; [code] is a stable public error code the interface translates. */
class RunnerRuleViolation(
    val code: String,
) : RuntimeException("Runner rule: $code") {
    companion object {
        const val INVALID_IDLE = "INVALID_RUNNER_IDLE"
        const val INVALID_RECYCLE = "INVALID_RUNNER_RECYCLE"
        const val INVALID_WORKERS = "INVALID_RUNNER_WORKERS"
        const val WORKERS_ABOVE_MAX = "RUNNER_WORKERS_ABOVE_MAX"
        const val INVALID_SOLVER_IDLE = "INVALID_SOLVER_IDLE"
        const val INVALID_FLARESOLVERR_URL = "INVALID_FLARESOLVERR_URL"
        const val INVALID_FLARESOLVERR_TIMEOUT = "INVALID_FLARESOLVERR_TIMEOUT"
        const val INVALID_OVERFLOW_QUOTA = "INVALID_OVERFLOW_QUOTA"
        const val INVALID_STALLED_CLIENT = "INVALID_STALLED_CLIENT"
        const val INVALID_ONLINE_IMAGES = "INVALID_ONLINE_IMAGES_PER_READING"
    }
}
