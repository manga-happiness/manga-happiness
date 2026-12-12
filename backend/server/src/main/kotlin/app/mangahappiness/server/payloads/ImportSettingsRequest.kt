package app.mangahappiness.server.payloads

import kotlinx.serialization.Serializable

@Serializable
data class ImportSettingsRequest(
    val maxFileBytes: Long? = null,
    val maxSessionBytes: Long? = null,
    val maxFiles: Int? = null,
)
