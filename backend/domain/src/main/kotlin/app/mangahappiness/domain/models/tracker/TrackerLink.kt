package app.mangahappiness.domain.models.tracker

/**
 * One user's work joined to one remote work through one connection. [revision] grows with every
 * replacement, so sends queued for an earlier link are never delivered. [remoteProgress] and
 * [lastError] describe the last exchange with the provider.
 */
data class TrackerLink(
    val id: String,
    val connectionId: String,
    val work: TrackerWorkKey,
    val remoteId: String,
    val remoteTitle: String,
    val remoteUrl: String? = null,
    val remoteChapters: Int? = null,
    val remoteProgress: Int? = null,
    val revision: Long = 1,
    val lastSyncAt: Long? = null,
    val lastError: String? = null,
    val pending: Boolean = false,
)
