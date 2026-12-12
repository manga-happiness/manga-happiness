package app.mangahappiness.infrastructure.runtime.channel

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * Decodes frames (see [ProcessFrames]) from a stream. Anything that is not a well-formed frame is
 * a [ProcessFrameFormatException] whose message never quotes the offending bytes. The length is
 * checked before anything is allocated.
 */
class ProcessFrameReader(
    private val input: InputStream,
) {
    /** One decoded frame: its JSON header and, for `chunk`, the raw payload. */
    class Frame(
        val header: JsonObject,
        val payload: ByteArray?,
    )

    /** Next frame, or null when the stream ends cleanly at a frame boundary. */
    fun next(): Frame? {
        val first = input.read()
        if (first < 0) return null
        val prefix = ByteArray(ProcessFrames.LENGTH_BYTES - 1)
        readFully(prefix)
        val size =
            (first.toLong() shl 24) or
                ((prefix[0].toLong() and 0xff) shl 16) or
                ((prefix[1].toLong() and 0xff) shl 8) or
                (prefix[2].toLong() and 0xff)
        if (size < 1 || size > ProcessFrames.FRAME_MAX_BYTES) throw ProcessFrameFormatException("frame length out of bounds")
        val body = ByteArray(size.toInt())
        readFully(body)
        val newline = body.indexOf(ProcessFrames.NEWLINE)
        if (newline < 0) throw ProcessFrameFormatException("header without newline")
        val header = header(body, newline)
        val rest = body.size - newline - 1
        if (ProcessFrames.type(header) != ProcessFrames.CHUNK) {
            if (rest != 0) throw ProcessFrameFormatException("trailing bytes after header")
            return Frame(header, null)
        }
        val declared =
            (header["n"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
                ?: throw ProcessFrameFormatException("chunk without size")
        if (declared < 1 || declared > ProcessFrames.CHUNK_MAX_BYTES || declared != rest.toLong()) {
            throw ProcessFrameFormatException("chunk size mismatch")
        }
        return Frame(header, body.copyOfRange(newline + 1, body.size))
    }

    private fun header(
        body: ByteArray,
        length: Int,
    ): JsonObject {
        val text =
            try {
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(body, 0, length))
                    .toString()
            } catch (_: CharacterCodingException) {
                throw ProcessFrameFormatException("header is not UTF-8")
            }
        val element =
            try {
                ProcessFrames.json.parseToJsonElement(text)
            } catch (_: SerializationException) {
                throw ProcessFrameFormatException("header is not JSON")
            } catch (_: IllegalArgumentException) {
                throw ProcessFrameFormatException("header is not JSON")
            }
        return element as? JsonObject ?: throw ProcessFrameFormatException("header is not an object")
    }

    private fun readFully(target: ByteArray) {
        var offset = 0
        while (offset < target.size) {
            val read = input.read(target, offset, target.size - offset)
            if (read < 0) throw ProcessFrameFormatException("end of stream inside a frame")
            offset += read
        }
    }
}
