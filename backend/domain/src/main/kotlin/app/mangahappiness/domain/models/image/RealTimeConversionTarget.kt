package app.mangahappiness.domain.models.image

/**
 * What a real-time conversion rule does with the images it covers: [DoNotConvert] serves them as they
 * are, an exception to the rules below it, and has neither quality nor filter; [Convert] writes the
 * [ImageConversionTarget] of a converting encoding (JPEG, WebP or PNG) with its non-empty filter.
 */
sealed interface RealTimeConversionTarget {
    data object DoNotConvert : RealTimeConversionTarget

    data class Convert(
        val target: ImageConversionTarget,
    ) : RealTimeConversionTarget {
        init {
            if (target.encoding == ImageEncoding.Keep) {
                throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.INVALID_FORMAT)
            }
        }
    }

    companion object {
        /**
         * The target a rule stores or a request sends: no [format] is [DoNotConvert], which takes no
         * [quality] ([ImageEncodingRuleViolation.INVALID_QUALITY]) and no format in [sources]
         * ([ImageEncodingRuleViolation.INVALID_SOURCE_FORMATS]); a [format] follows [ImageEncoding.of]
         * and needs a non-empty [sources] ([ImageEncodingRuleViolation.EMPTY_SOURCE_FORMATS] when it is
         * null or empty).
         */
        fun of(
            format: ImageFormat?,
            quality: Int?,
            sources: Set<ImageFormat>?,
        ): RealTimeConversionTarget {
            if (format == null) {
                if (quality != null) throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.INVALID_QUALITY)
                if (!sources.isNullOrEmpty()) throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.INVALID_SOURCE_FORMATS)
                return DoNotConvert
            }
            return Convert(ImageConversionTarget(ImageEncoding.of(format, quality), sources.orEmpty()))
        }
    }
}
