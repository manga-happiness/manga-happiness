package app.mangahappiness.domain.models.source

/** How many automatic challenge resolutions the runner may run at once, shared by every source. */
data class ChallengeSolverSettings(
    val maxConcurrent: Int = DEFAULT_CONCURRENCY,
) {
    init {
        require(maxConcurrent in 1..MAX_CONCURRENCY)
    }

    companion object {
        const val DEFAULT_CONCURRENCY = 1
        const val MAX_CONCURRENCY = 8
    }
}
