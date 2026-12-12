package app.mangahappiness.domain.models.download

import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageEncodingRuleViolation
import app.mangahappiness.domain.models.image.ImageFormat

/**
 * The global download settings. [imageEncoding] is how saved chapter images are converted
 * ([ImageEncoding.Keep] by default: not converted), [imageQuality] the quality the settings keep for
 * the interface even while nothing uses it (no conversion, or PNG, which has no quality; by default
 * the encoding's, else 100) and [imageSourceFormats] the "convert only from" filter (every format by
 * default), also kept while nothing is converted. A quality outside 1..100, an encoding whose quality
 * is not [imageQuality] or a conversion with an empty filter is an [ImageEncodingRuleViolation].
 */
data class DownloadSettings(
    val maxSources: Int = 2,
    val maxPages: Int = 4,
    val splitTargetHeightPx: Int = 4096,
    val saveAsCbz: Boolean = true,
    val splitTallImages: Boolean = true,
    val imageEncoding: ImageEncoding = ImageEncoding.Keep,
    val imageQuality: Int = quality(imageEncoding) ?: ImageEncoding.MAX_QUALITY,
    val imageSourceFormats: Set<ImageFormat> = ImageConversionTarget.ALL_SOURCE_FORMATS,
) {
    init {
        require(maxSources > 0 && maxPages > 0 && splitTargetHeightPx > 0) { "Download limits must be positive integers" }
        if (imageQuality !in ImageEncoding.MIN_QUALITY..ImageEncoding.MAX_QUALITY) {
            throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.INVALID_QUALITY)
        }
        if (quality(imageEncoding)?.let { it != imageQuality } == true) {
            throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.INVALID_QUALITY)
        }
        // A conversion needs a filter that is not empty.
        ImageConversionTarget(imageEncoding, imageSourceFormats)
    }

    /**
     * The options each job keeps from these settings when it is admitted: the filter only with a
     * conversion, every format otherwise.
     */
    fun outputOptions(): OutputOptions =
        OutputOptions(
            saveAsCbz,
            splitTallImages,
            splitTargetHeightPx,
            imageEncoding,
            if (imageEncoding == ImageEncoding.Keep) ImageConversionTarget.ALL_SOURCE_FORMATS else imageSourceFormats,
        )

    private companion object {
        fun quality(encoding: ImageEncoding): Int? =
            when (encoding) {
                ImageEncoding.Keep -> null
                is ImageEncoding.Jpeg -> encoding.quality
                is ImageEncoding.Webp -> encoding.quality
                ImageEncoding.Png -> null
            }
    }
}
