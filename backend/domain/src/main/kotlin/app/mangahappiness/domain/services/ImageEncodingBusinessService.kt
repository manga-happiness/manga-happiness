package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat

/**
 * The one rule for the encoding each image is written with, shared by the maintenance conversion,
 * downloads and imports: whether an image is written again for a target, and in which format, given
 * its real format, its animation and its size.
 */
object ImageEncodingBusinessService {
    /** The largest width or height libwebp writes. */
    const val WEBP_MAX_SIDE = 16_383

    /** The largest width or height a JPEG holds. */
    const val JPEG_MAX_SIDE = 65_535

    /**
     * How an image whose real format (read from its header) is [actual], of [width] x [height], is
     * written for [target]:
     * - [ImageEncoding.Keep] when [target]'s encoding is [ImageEncoding.Keep], [actual] is not in
     *   [target]'s sources, the image is [animated] or it is already in [target]'s format;
     * - [ImageEncoding.Keep] when a side exceeds [JPEG_MAX_SIDE], whatever the target (PNG included);
     * - with a WebP target and a side above [WEBP_MAX_SIDE], JPEG at the target's quality, or
     *   [ImageEncoding.Keep] for an image that already is a JPEG (no size sends a PNG target to JPEG);
     * - [target]'s encoding otherwise.
     *
     * Whenever this answers [ImageEncoding.Keep] for a static 1 x 1 image, it answers
     * [ImageEncoding.Keep] for every animation and size, whatever the target and its sources, so a
     * caller may settle those cases before asking the engine about animation or size.
     */
    fun writeAs(
        actual: ImageFormat,
        animated: Boolean,
        width: Int,
        height: Int,
        target: ImageConversionTarget,
    ): ImageEncoding {
        val encoding = target.encoding
        if (encoding == ImageEncoding.Keep || actual !in target.sources || animated || actual == encoding.format) {
            return ImageEncoding.Keep
        }
        val side = maxOf(width, height)
        if (side > JPEG_MAX_SIDE) return ImageEncoding.Keep
        if (encoding is ImageEncoding.Webp && side > WEBP_MAX_SIDE) {
            return if (actual == ImageFormat.JPEG) ImageEncoding.Keep else ImageEncoding.Jpeg(encoding.quality)
        }
        return encoding
    }

    /**
     * The encoding of one part, of [width] x [height], of a split image whose real format is
     * [actual]; a part has no format of its own. JPEG 100 (as parts have always been written) when
     * [target]'s encoding is [ImageEncoding.Keep] or [actual] is not in [target]'s sources; otherwise
     * [target]'s encoding when the part fits it (PNG always does), or JPEG at the target's quality
     * when a WebP target cannot hold it.
     */
    fun partEncoding(
        actual: ImageFormat,
        target: ImageConversionTarget,
        width: Int,
        height: Int,
    ): ImageEncoding {
        if (actual !in target.sources) return ImageEncoding.Jpeg(ImageEncoding.MAX_QUALITY)
        return when (val encoding = target.encoding) {
            ImageEncoding.Keep -> ImageEncoding.Jpeg(ImageEncoding.MAX_QUALITY)
            is ImageEncoding.Jpeg -> encoding
            is ImageEncoding.Webp -> if (maxOf(width, height) > WEBP_MAX_SIDE) ImageEncoding.Jpeg(encoding.quality) else encoding
            ImageEncoding.Png -> encoding
        }
    }

    /**
     * The JPEG an image falls back to when [target] cannot be written: [target]'s quality, or 100 for
     * [ImageEncoding.Keep] and [ImageEncoding.Png], which have none.
     */
    fun jpegFallback(target: ImageEncoding): ImageEncoding.Jpeg =
        when (target) {
            ImageEncoding.Keep -> ImageEncoding.Jpeg(ImageEncoding.MAX_QUALITY)
            is ImageEncoding.Jpeg -> ImageEncoding.Jpeg(target.quality)
            is ImageEncoding.Webp -> ImageEncoding.Jpeg(target.quality)
            ImageEncoding.Png -> ImageEncoding.Jpeg(ImageEncoding.MAX_QUALITY)
        }
}
