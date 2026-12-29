package app.mangahappiness.server.payloads

import kotlinx.serialization.Serializable

@Serializable
data class RepositoryRefreshesView(
    val intervalHours: Int?,
    val updateSources: Boolean,
    val nextScheduledAt: Long?,
    /** Sources whose update waits for their downloads to end. */
    val updatesWaiting: Boolean,
    val running: RepositoryRefreshRunView?,
    val latest: RepositoryRefreshRunView?,
)
