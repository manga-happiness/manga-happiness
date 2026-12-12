package app.mangahappiness.domain.models.apikey

/**
 * The media type an OPDS key announces for whole CBZ chapters: the current IANA one, or a deprecated
 * one for older clients that do not offer the download otherwise.
 */
enum class CbzMediaType(
    val wire: String,
    val mediaType: String,
) {
    MODERN("modern", "application/vnd.comicbook+zip"),
    LEGACY("legacy", "application/x-cbz"),
    COMPATIBLE("compatible", "application/x-cbr"),
    ;

    companion object {
        fun fromWire(value: String): CbzMediaType =
            entries.firstOrNull { it.wire == value }
                ?: throw ReadingApiKeyRuleViolation(ReadingApiKeyRuleViolation.INVALID_MEDIA_TYPE)
    }
}
