package app.mangahappiness.application

/**
 * Typed failures of the chapter maintenance administration; [code] is a stable public code. A
 * [ALREADY_RUNNING] is a conflict, the other codes are validation errors of the request.
 */
class ChapterMaintenanceFailure(
    val code: String,
) : RuntimeException("Chapter maintenance: $code") {
    companion object {
        /** A maintenance run of any kind is running or cancelling; only one runs at a time. */
        const val ALREADY_RUNNING = "CONVERSION_ALREADY_RUNNING"

        /** The target image format is not JPEG, WebP or PNG. */
        const val INVALID_FORMAT = "INVALID_IMAGE_FORMAT"

        /** A JPEG or WebP quality missing or outside 1..100, or a quality given to PNG. */
        const val INVALID_QUALITY = "INVALID_IMAGE_QUALITY"

        /** The "convert only from" filter lists no format. */
        const val EMPTY_SOURCE_FORMATS = "EMPTY_IMAGE_SOURCE_FORMATS"

        /** The "convert only from" filter lists an unknown or repeated format. */
        const val INVALID_SOURCE_FORMATS = "INVALID_IMAGE_SOURCE_FORMATS"

        /** The target container is not `CBZ` or `FOLDER`. */
        const val INVALID_TARGET = "INVALID_CONTAINER_TARGET"

        /** A chosen server category does not exist. */
        const val CATEGORY_NOT_FOUND = "CATEGORY_NOT_FOUND"
    }
}
