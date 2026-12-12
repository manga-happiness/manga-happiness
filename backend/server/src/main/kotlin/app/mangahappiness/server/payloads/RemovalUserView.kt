package app.mangahappiness.server.payloads

import kotlinx.serialization.Serializable

@Serializable
data class RemovalUserView(
    val id: String,
    val username: String,
    val disabled: Boolean,
)
