package app.mangahappiness.infrastructure.runtime.channel

import kotlinx.serialization.json.JsonObject

/**
 * A decoded frame whose header passed the contract: its type `t`, the JSON header and, only for
 * `chunk`, the raw bytes that followed the header in the same frame.
 */
class ProcessMessage(
    val type: String,
    val header: JsonObject,
    val payload: ByteArray?,
)
