package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.source.repository.RepositoryRefreshRun
import kotlinx.serialization.Serializable

@Serializable
data class RepositoryRefreshRunView(
    val origin: String,
    val startedAt: Long,
    val finishedAt: Long?,
    val refreshed: Int,
    val failed: Int,
    val updatesAvailable: Int,
    val updatesStarted: Int,
) {
    companion object {
        fun of(value: RepositoryRefreshRun) =
            RepositoryRefreshRunView(
                value.origin.name,
                value.startedAt,
                value.finishedAt,
                value.refreshed,
                value.failed,
                value.updatesAvailable,
                value.updatesStarted,
            )
    }
}
