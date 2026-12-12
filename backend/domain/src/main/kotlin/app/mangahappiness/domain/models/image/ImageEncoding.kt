package app.mangahappiness.domain.models.image

/**
 * How an image is written: [Keep] leaves it in its own format, [Jpeg] and [Webp] encode it with a
 * quality from [MIN_QUALITY] to [MAX_QUALITY] (any other quality is an [ImageEncodingRuleViolation]),
 * and [Png] encodes it losslessly, without a quality.
 */
sealed interface ImageEncoding {
    /** The format this encoding writes, or null for [Keep]. */
    val format: ImageFormat?

    data object Keep : ImageEncoding {
        override val format: ImageFormat? = null
    }

    data class Jpeg(
        val quality: Int,
    ) : ImageEncoding {
        override val format: ImageFormat = ImageFormat.JPEG

        init {
            checkQuality(quality)
        }
    }

    data class Webp(
        val quality: Int,
    ) : ImageEncoding {
        override val format: ImageFormat = ImageFormat.WEBP

        init {
            checkQuality(quality)
        }
    }

    /** Lossless PNG, which keeps transparency and has no quality. */
    data object Png : ImageEncoding {
        override val format: ImageFormat = ImageFormat.PNG
    }

    companion object {
        const val MIN_QUALITY = 1
        const val MAX_QUALITY = 100

        /**
         * The encoding that writes [format] at [quality]: JPEG and WebP need a quality from
         * [MIN_QUALITY] to [MAX_QUALITY] and PNG takes none, so a missing, extra or out-of-range
         * quality is [ImageEncodingRuleViolation.INVALID_QUALITY]; GIF and AVIF are not written and
         * are [ImageEncodingRuleViolation.INVALID_FORMAT].
         */
        fun of(
            format: ImageFormat,
            quality: Int?,
        ): ImageEncoding =
            when (format) {
                ImageFormat.JPEG -> Jpeg(quality ?: invalidQuality())
                ImageFormat.WEBP -> Webp(quality ?: invalidQuality())
                ImageFormat.PNG -> if (quality == null) Png else invalidQuality()
                else -> throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.INVALID_FORMAT)
            }

        private fun invalidQuality(): Nothing = throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.INVALID_QUALITY)

        private fun checkQuality(quality: Int) {
            if (quality !in MIN_QUALITY..MAX_QUALITY) invalidQuality()
        }
    }
}
