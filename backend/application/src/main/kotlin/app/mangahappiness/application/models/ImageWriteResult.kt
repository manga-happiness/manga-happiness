package app.mangahappiness.application.models

import app.mangahappiness.domain.models.image.ImageFormat
import java.nio.file.Path

/** What `ImageEncodingWriter` did with one image. */
sealed interface ImageWriteResult {
    /** The image stays as it is: already in the target format, animated, too large, or nothing to convert. */
    data object Kept : ImageWriteResult

    /**
     * The image was written to [file], in the scratch folder the caller gave, whose header announces
     * [format] (the file's extension) and the original's width and height, of [bytes]; [reason]
     * tells whether [format] is the target's or JPEG instead.
     */
    data class Written(
        val file: Path,
        val format: ImageFormat,
        val reason: ImageWriteReason,
        val bytes: Long,
    ) : ImageWriteResult
}
