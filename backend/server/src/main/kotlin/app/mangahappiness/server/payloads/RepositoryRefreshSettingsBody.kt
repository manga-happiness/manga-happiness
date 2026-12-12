package app.mangahappiness.server.payloads

import kotlinx.serialization.Serializable

@Serializable
data class RepositoryRefreshSettingsBody(
    val intervalHours: Int? = null,
)
