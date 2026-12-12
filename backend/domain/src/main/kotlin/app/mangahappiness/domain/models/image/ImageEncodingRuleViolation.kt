package app.mangahappiness.domain.models.image

/** An image encoding was rejected; [code] is a stable public error code the interface translates. */
class ImageEncodingRuleViolation(
    val code: String,
) : RuntimeException("Image encoding rule: $code") {
    companion object {
        /** A JPEG or WebP quality missing or outside 1..100, or a quality given to PNG. */
        const val INVALID_QUALITY = "INVALID_IMAGE_QUALITY"

        /** Only JPEG, WebP and PNG are written. */
        const val INVALID_FORMAT = "INVALID_IMAGE_FORMAT"

        /** A conversion with an empty "convert only from" filter, which would convert nothing. */
        const val EMPTY_SOURCE_FORMATS = "EMPTY_IMAGE_SOURCE_FORMATS"

        /** A "convert only from" filter text with an unknown, blank or repeated format name. */
        const val INVALID_SOURCE_FORMATS = "INVALID_IMAGE_SOURCE_FORMATS"
    }
}
