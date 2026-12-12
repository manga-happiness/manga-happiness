package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageEncodingRuleViolation
import app.mangahappiness.domain.models.image.ImageFormat
import kotlinx.serialization.Serializable

@Serializable
data class DownloadSettingsBody(
    val maxSources: Int = 2,
    val maxPages: Int = 4,
    val splitTargetHeightPx: Int = 4096,
    val saveAsCbz: Boolean = true,
    val splitTallImages: Boolean = true,
    /** `JPEG`, `WEBP` or `PNG` to convert saved chapter images, or null to keep them as they are. */
    val imageFormat: String? = null,
    /**
     * The conversion quality, 1..100, kept even while nothing uses it: JPEG and WebP are written with
     * it, PNG has none and leaves it as the number the screen shows.
     */
    val imageQuality: Int = ImageEncoding.MAX_QUALITY,
    /**
     * The "convert only from" filter: format names (`JPEG`, `PNG`, `GIF`, `WEBP`, `AVIF`), every
     * format when absent; kept even while nothing is converted. Answered in canonical order.
     */
    val sourceFormats: List<String>? = null,
) {
    /**
     * The settings of this body; an invalid format, quality or filter, or a conversion with an empty
     * filter, is an [ImageEncodingRuleViolation] (422).
     */
    fun settings(): DownloadSettings {
        val encoding =
            imageFormat?.let { name ->
                val format =
                    ImageFormat.entries.firstOrNull { it.name == name }
                        ?: throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.INVALID_FORMAT)
                // PNG has no quality: the body's quality is only the number the screen keeps.
                ImageEncoding.of(format, imageQuality.takeUnless { format == ImageFormat.PNG })
            } ?: ImageEncoding.Keep
        val sources = sourceFormats?.let(ImageConversionTarget::sourcesOf) ?: ImageConversionTarget.ALL_SOURCE_FORMATS
        return DownloadSettings(maxSources, maxPages, splitTargetHeightPx, saveAsCbz, splitTallImages, encoding, imageQuality, sources)
    }

    companion object {
        fun of(value: DownloadSettings) =
            DownloadSettingsBody(
                value.maxSources,
                value.maxPages,
                value.splitTargetHeightPx,
                value.saveAsCbz,
                value.splitTallImages,
                value.imageEncoding.format?.name,
                value.imageQuality,
                ImageConversionTarget.sourceNames(value.imageSourceFormats),
            )
    }
}
