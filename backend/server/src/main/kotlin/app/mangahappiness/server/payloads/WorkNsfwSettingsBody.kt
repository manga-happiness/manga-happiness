package app.mangahappiness.server.payloads

import kotlinx.serialization.Serializable

@Serializable
data class WorkNsfwSettingsBody(
    val propagateSourceNsfw: Boolean,
)
