package app.mangahappiness.application.models

import java.util.Base64

/**
 * Position in the log buffer of one start of the backend ([runId]): the records after it have a
 * higher [sequence]. Travels as the opaque base64url text of `v1|runId|sequence`.
 */
data class LogCursor(
    val runId: String,
    val sequence: Long,
) {
    init {
        require(runId.matches(RUN_ID)) { "Invalid log run" }
        require(sequence >= 0) { "Invalid log sequence" }
    }

    fun encode(): String = Base64.getUrlEncoder().withoutPadding().encodeToString("$VERSION|$runId|$sequence".encodeToByteArray())

    companion object {
        private const val VERSION = "v1"
        private const val MAX_TEXT = 128
        private val RUN_ID = Regex("[0-9a-f-]{1,64}")

        /** The cursor [text] encodes, or null when it is not a cursor of this format. */
        fun decode(text: String): LogCursor? {
            if (text.length > MAX_TEXT) return null
            val plain = runCatching { Base64.getUrlDecoder().decode(text).decodeToString() }.getOrNull() ?: return null
            val parts = plain.split('|')
            if (parts.size != 3 || parts[0] != VERSION || !parts[1].matches(RUN_ID)) return null
            val sequence = parts[2].toLongOrNull()?.takeIf { it >= 0 } ?: return null
            return LogCursor(parts[1], sequence)
        }
    }
}
