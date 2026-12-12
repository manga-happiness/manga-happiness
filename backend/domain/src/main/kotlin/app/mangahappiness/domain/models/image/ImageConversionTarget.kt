package app.mangahappiness.domain.models.image

/**
 * What a conversion writes: [encoding], applied only to images whose real format is in [sources]
 * (the "convert only from" filter); an image outside it is kept as if [encoding] were
 * [ImageEncoding.Keep]. A converting [encoding] with an empty [sources] is
 * [ImageEncodingRuleViolation.EMPTY_SOURCE_FORMATS]; [ImageEncoding.Keep] accepts any filter, which
 * it never uses. A filter is stored as its canonical text ([sourcesText], [parseSources]).
 */
data class ImageConversionTarget(
    val encoding: ImageEncoding,
    val sources: Set<ImageFormat>,
) {
    init {
        if (encoding != ImageEncoding.Keep && sources.isEmpty()) {
            throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.EMPTY_SOURCE_FORMATS)
        }
    }

    companion object {
        /** Every format the platform stores: the filter of a conversion that converts from anything. */
        val ALL_SOURCE_FORMATS: Set<ImageFormat> = ImageFormat.entries.toSet()

        private const val SEPARATOR = ","

        /** [encoding] applied to every source format, as before the filter existed. */
        fun allSources(encoding: ImageEncoding): ImageConversionTarget = ImageConversionTarget(encoding, ALL_SOURCE_FORMATS)

        /**
         * The canonical text of [sources]: the format names sorted alphabetically and joined by
         * commas without spaces (`AVIF,GIF,JPEG,PNG,WEBP` for all of them), or empty for no format.
         */
        fun sourcesText(sources: Set<ImageFormat>): String = sourceNames(sources).joinToString(SEPARATOR)

        /**
         * The filter [text] names, in any order: empty text is no format, and an unknown, blank or
         * repeated name is [ImageEncodingRuleViolation.INVALID_SOURCE_FORMATS].
         */
        fun parseSources(text: String): Set<ImageFormat> {
            if (text.isEmpty()) return emptySet()
            val names = text.split(SEPARATOR)
            val formats =
                names
                    .map { name ->
                        ImageFormat.entries.firstOrNull { it.name == name }
                            ?: throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.INVALID_SOURCE_FORMATS)
                    }.toSet()
            if (formats.size != names.size) throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.INVALID_SOURCE_FORMATS)
            return formats
        }

        /**
         * The filter of the format [names] a request lists, in any order: no name is no format, and an
         * unknown or repeated name is [ImageEncodingRuleViolation.INVALID_SOURCE_FORMATS].
         */
        fun sourcesOf(names: Collection<String>): Set<ImageFormat> {
            val formats =
                names
                    .map { name ->
                        ImageFormat.entries.firstOrNull { it.name == name }
                            ?: throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.INVALID_SOURCE_FORMATS)
                    }.toSet()
            if (formats.size != names.size) throw ImageEncodingRuleViolation(ImageEncodingRuleViolation.INVALID_SOURCE_FORMATS)
            return formats
        }

        /** The names of [sources] in the canonical order of [sourcesText]. */
        fun sourceNames(sources: Set<ImageFormat>): List<String> = sources.map { it.name }.sorted()
    }
}
