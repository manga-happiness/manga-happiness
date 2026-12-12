package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.tracker.TrackerConnection
import kotlinx.serialization.Serializable

/** A connection as the interface sees it: status and account metadata, never a credential. */
@Serializable
data class TrackerConnectionView(
    val id: String,
    val provider: String,
    val accountName: String,
    val state: String,
    val sendOnRead: Boolean,
    val syncOnOpen: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
) {
    companion object {
        fun of(value: TrackerConnection) =
            TrackerConnectionView(
                value.id,
                value.provider,
                value.accountName,
                value.state.wire,
                value.sendOnRead,
                value.syncOnOpen,
                value.createdAt,
                value.updatedAt,
            )
    }
}
