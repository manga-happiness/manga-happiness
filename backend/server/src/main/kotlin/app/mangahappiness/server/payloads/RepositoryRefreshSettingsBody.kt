package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.source.repository.RepositoryRefreshSettings
import kotlinx.serialization.Serializable

@Serializable
data class RepositoryRefreshSettingsBody(
    val intervalHours: Int? = null,
    val updateSources: Boolean = true,
) {
    fun settings() = RepositoryRefreshSettings(intervalHours, updateSources)
}
