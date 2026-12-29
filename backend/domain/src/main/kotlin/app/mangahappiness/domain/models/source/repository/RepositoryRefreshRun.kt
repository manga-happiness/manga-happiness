package app.mangahappiness.domain.models.source.repository

/**
 * One refresh of every registered repository index: how many indexes were read, how many failed
 * (their last valid catalog is kept), how many offers are newer than the installed version and how
 * many of those updates a scheduled run started.
 * [finishedAt] is null while the run is in progress.
 */
data class RepositoryRefreshRun(
    val origin: RepositoryRefreshOrigin,
    val startedAt: Long,
    val finishedAt: Long? = null,
    val refreshed: Int = 0,
    val failed: Int = 0,
    val updatesAvailable: Int = 0,
    val updatesStarted: Int = 0,
)
