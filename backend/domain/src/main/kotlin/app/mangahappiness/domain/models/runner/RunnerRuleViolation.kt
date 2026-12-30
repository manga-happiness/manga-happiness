package app.mangahappiness.domain.models.runner

/**
 * A runner setting was rejected; [code] is a stable public error code the interface translates, and [item] the position
 * of the refused entry when the setting is a list.
 */
class RunnerRuleViolation(
    val code: String,
    val item: Int? = null,
) : RuntimeException("Runner rule: $code") {
    companion object {
        const val INVALID_IDLE = "INVALID_RUNNER_IDLE"
        const val INVALID_RECYCLE = "INVALID_RUNNER_RECYCLE"
        const val INVALID_WORKERS = "INVALID_RUNNER_WORKERS"
        const val WORKERS_ABOVE_MAX = "RUNNER_WORKERS_ABOVE_MAX"
        const val INVALID_SOLVER_IDLE = "INVALID_SOLVER_IDLE"
        const val INVALID_SOLVER_NAME = "INVALID_SOLVER_NAME"
        const val INVALID_SOLVER_URL = "INVALID_SOLVER_URL"
        const val INVALID_SOLVER_TIMEOUT = "INVALID_SOLVER_TIMEOUT"
        const val INVALID_SOLVER_SCOPE = "INVALID_SOLVER_SCOPE"
        const val DUPLICATE_SOLVER = "DUPLICATE_SOLVER"
        const val TOO_MANY_SOLVERS = "TOO_MANY_SOLVERS"
        const val INVALID_OVERFLOW_QUOTA = "INVALID_OVERFLOW_QUOTA"
        const val INVALID_STALLED_CLIENT = "INVALID_STALLED_CLIENT"
        const val INVALID_ONLINE_IMAGES = "INVALID_ONLINE_IMAGES_PER_READING"
    }
}
