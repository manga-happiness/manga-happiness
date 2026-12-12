package app.mangahappiness.domain.models.download

import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageEncodingRuleViolation
import app.mangahappiness.domain.models.image.ImageFormat

/**
 * The output options a job keeps from the settings at admission: the container, the split of tall
 * images and how its images are converted ([imageEncoding], [ImageEncoding.Keep] when they are not)
 * from which real formats ([imageSourceFormats], the "convert only from" filter; every format by
 * default, as jobs admitted before the filter). A converting encoding with an empty filter is an
 * [ImageEncodingRuleViolation]; a job that does not convert keeps no filter, so its filter is every
 * format.
 */
data class OutputOptions(
    val saveAsCbz: Boolean,
    val splitTallImages: Boolean,
    val splitTargetHeightPx: Int,
    val imageEncoding: ImageEncoding = ImageEncoding.Keep,
    val imageSourceFormats: Set<ImageFormat> = ImageConversionTarget.ALL_SOURCE_FORMATS,
) {
    /** The conversion of this job's images, the one value the encoding rule reads. */
    val imageTarget: ImageConversionTarget = ImageConversionTarget(imageEncoding, imageSourceFormats)

    init {
        require(imageEncoding != ImageEncoding.Keep || imageSourceFormats == ImageConversionTarget.ALL_SOURCE_FORMATS) {
            "A job that does not convert its images has no filter"
        }
    }

    /** These options without any image conversion, as a chapter whose conversion failed is built. */
    fun withoutConversion(): OutputOptions =
        copy(imageEncoding = ImageEncoding.Keep, imageSourceFormats = ImageConversionTarget.ALL_SOURCE_FORMATS)
}
