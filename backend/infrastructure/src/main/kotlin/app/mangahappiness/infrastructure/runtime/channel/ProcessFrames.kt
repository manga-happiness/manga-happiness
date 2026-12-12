package app.mangahappiness.infrastructure.runtime.channel

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Frame format of the private process contract, both directions: a 4-byte unsigned big-endian
 * length N (1 ≤ N ≤ [FRAME_MAX_BYTES]) followed by N bytes. Those bytes are a UTF-8 JSON object
 * header terminated by one `\n`; a `chunk` header (`{"t":"chunk","op":…,"n":k}`) is followed by
 * exactly k raw bytes (k ≤ [CHUNK_MAX_BYTES]) inside the same frame, every other header by
 * nothing. Constants mirror `packages/runtime-protocol/src/types.ts`.
 */
object ProcessFrames {
    const val CHUNK_MAX_BYTES = 256 * 1024
    const val FRAME_MAX_BYTES = 2 * 1024 * 1024
    const val CHUNK = "chunk"
    internal const val LENGTH_BYTES = 4
    internal const val NEWLINE = '\n'.code.toByte()

    /** Compact printing never emits a raw newline, so the first `\n` always ends the header. */
    internal val json: Json = Json { prettyPrint = false }

    /** The `t` of [header] when it is a JSON string, otherwise null. */
    fun type(header: JsonObject): String? = (header["t"] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** Encodes one frame; throws [ProcessFrameFormatException] when it would break the format. */
    fun encode(
        header: JsonObject,
        payload: ByteArray? = null,
    ): ByteArray {
        val headerBytes = json.encodeToString(JsonObject.serializer(), header).encodeToByteArray()
        val size = headerBytes.size + 1 + (payload?.size ?: 0)
        if (size > FRAME_MAX_BYTES) throw ProcessFrameFormatException("frame too large")
        if (payload != null && (type(header) != CHUNK || payload.size > CHUNK_MAX_BYTES)) {
            throw ProcessFrameFormatException("payload outside a chunk")
        }
        val frame = ByteArray(LENGTH_BYTES + size)
        frame[0] = (size ushr 24).toByte()
        frame[1] = (size ushr 16).toByte()
        frame[2] = (size ushr 8).toByte()
        frame[3] = size.toByte()
        headerBytes.copyInto(frame, LENGTH_BYTES)
        frame[LENGTH_BYTES + headerBytes.size] = NEWLINE
        payload?.copyInto(frame, LENGTH_BYTES + headerBytes.size + 1)
        return frame
    }
}
