package app.mangahappiness.application.services

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.models.SourceImage

/** Validation shared by every cover obtained from a source, stored or not. */
object CoverImages {
    const val MAX_BYTES = 8 * 1024 * 1024

    private val types = setOf("image/jpeg", "image/png", "image/webp", "image/gif", "image/avif")

    /** Reads and validates a cover, closing [image]; returns the normalized content type and the bytes. */
    fun read(image: SourceImage): Pair<String, ByteArray> =
        image.use {
            val type =
                it.contentType
                    .substringBefore(';')
                    .trim()
                    .lowercase()
            if (type !in types) throw SourceFailure("INVALID_IMAGE")
            val bytes = it.input.readNBytes(MAX_BYTES + 1)
            if (bytes.size > MAX_BYTES) throw SourceFailure("COVER_TOO_LARGE")
            if (bytes.isEmpty() || (it.contentLength != null && it.contentLength != bytes.size.toLong())) {
                throw SourceFailure("TRUNCATED_IMAGE")
            }
            type to bytes
        }
}
