package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat

/**
 * The encoding stored as an `image_format` and `image_quality` pair: a null format is
 * [ImageEncoding.Keep], whatever the quality; otherwise the format is written at [quality] (none for PNG).
 */
internal fun storedImageEncoding(
    format: String?,
    quality: Int?,
): ImageEncoding = format?.let { ImageEncoding.of(ImageFormat.valueOf(it), quality) } ?: ImageEncoding.Keep

/**
 * The encoding of the download settings, whose `image_quality` is the number the settings screen
 * keeps whatever the format: only JPEG and WebP are written with it.
 */
internal fun storedSettingsImageEncoding(
    format: String?,
    quality: Int,
): ImageEncoding = storedImageEncoding(format, quality.takeUnless { format == ImageFormat.PNG.name })

/** The format an encoding writes, by name, or null for [ImageEncoding.Keep]. */
internal fun ImageEncoding.storedFormat(): String? = format?.name

/** The quality an encoding writes, or null for [ImageEncoding.Keep] and [ImageEncoding.Png]. */
internal fun ImageEncoding.storedQuality(): Int? =
    when (this) {
        ImageEncoding.Keep, ImageEncoding.Png -> null
        is ImageEncoding.Jpeg -> quality
        is ImageEncoding.Webp -> quality
    }

/** The filter stored in an `image_source_formats` column: null is every format, as before the filter existed. */
internal fun storedSourceFormats(text: String?): Set<ImageFormat> =
    text?.let(ImageConversionTarget::parseSources) ?: ImageConversionTarget.ALL_SOURCE_FORMATS

/** The `image_source_formats` value of [sources]: null for every format, else its canonical text. */
internal fun sourceFormatsColumn(sources: Set<ImageFormat>): String? =
    if (sources == ImageConversionTarget.ALL_SOURCE_FORMATS) null else ImageConversionTarget.sourcesText(sources)
