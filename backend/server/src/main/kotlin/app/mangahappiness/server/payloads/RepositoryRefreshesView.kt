package app.mangahappiness.server.payloads

import kotlinx.serialization.Serializable

@Serializable
data class RepositoryRefreshesView(
    val intervalHours: Int?,
    val nextScheduledAt: Long?,
    val running: RepositoryRefreshRunView?,
    val latest: RepositoryRefreshRunView?,
)
