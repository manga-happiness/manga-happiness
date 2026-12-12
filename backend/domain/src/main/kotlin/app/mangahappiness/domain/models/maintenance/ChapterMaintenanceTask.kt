package app.mangahappiness.domain.models.maintenance

import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageEncodingRuleViolation

/**
 * What a chapter maintenance run does to each of its chapters, with the parameters of its kind;
 * [kind] is derived from the task, never stored apart from it.
 */
sealed interface ChapterMaintenanceTask {
    val kind: ChapterMaintenanceKind

    /**
     * Converts to [encoding] (JPEG, WebP or PNG) the static images that are not in its format and
     * whose real format is in [sources] (the "convert only from" filter: every format by default, as
     * runs recorded before the filter). An empty filter is an [ImageEncodingRuleViolation].
     */
    data class ImageFormat(
        val encoding: ImageEncoding,
        val sources: Set<app.mangahappiness.domain.models.image.ImageFormat> = ImageConversionTarget.ALL_SOURCE_FORMATS,
    ) : ChapterMaintenanceTask {
        init {
            require(encoding != ImageEncoding.Keep) { "An image conversion writes JPEG, WebP or PNG" }
        }

        /** The conversion of each image of the run, the one value the encoding rule reads. */
        val target: ImageConversionTarget = ImageConversionTarget(encoding, sources)

        override val kind: ChapterMaintenanceKind get() = ChapterMaintenanceKind.IMAGE_FORMAT

        /** The format the converted images are written in. */
        val format: app.mangahappiness.domain.models.image.ImageFormat get() = checkNotNull(encoding.format)

        /** The quality the converted images are written with, from 1 to 100, or null for PNG, which has none. */
        val quality: Int?
            get() =
                when (encoding) {
                    is ImageEncoding.Jpeg -> encoding.quality
                    is ImageEncoding.Webp -> encoding.quality
                    ImageEncoding.Png -> null
                    ImageEncoding.Keep -> error("An image conversion writes JPEG, WebP or PNG")
                }
    }

    /** Moves each output that is not already one into [target]: a folder of images or a CBZ. */
    data class Container(
        val target: OutputFormat,
    ) : ChapterMaintenanceTask {
        override val kind: ChapterMaintenanceKind get() = ChapterMaintenanceKind.CONTAINER
    }
}
