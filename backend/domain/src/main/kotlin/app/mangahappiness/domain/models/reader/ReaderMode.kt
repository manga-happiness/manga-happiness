package app.mangahappiness.domain.models.reader

/** How chapter images are presented: one continuous strip or one screen at a time. */
enum class ReaderMode(
    val wire: String,
) {
    AUTOMATIC("automatic"),
    VERTICAL("vertical"),
    PAGED("paged"),
    ;

    companion object {
        fun fromWire(value: String): ReaderMode =
            entries.firstOrNull { it.wire == value } ?: throw ReaderRuleViolation(ReaderRuleViolation.INVALID_MODE)
    }
}
