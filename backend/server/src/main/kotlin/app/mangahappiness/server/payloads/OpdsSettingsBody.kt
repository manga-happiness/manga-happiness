package app.mangahappiness.server.payloads

import kotlinx.serialization.Serializable

@Serializable
data class OpdsSettingsBody(
    val allowed: Boolean,
)
