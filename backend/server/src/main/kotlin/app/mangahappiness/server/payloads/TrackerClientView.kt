package app.mangahappiness.server.payloads

import app.mangahappiness.application.models.TrackerClientInfo
import kotlinx.serialization.Serializable

/** A provider client for administrators: the client id is shown, the secret only as set or not. */
@Serializable
data class TrackerClientView(
    val provider: String,
    val name: String,
    val clientId: String?,
    val secretSet: Boolean,
    val required: Boolean,
) {
    companion object {
        fun of(value: TrackerClientInfo) = TrackerClientView(value.provider, value.name, value.clientId, value.secretSet, value.required)
    }
}
