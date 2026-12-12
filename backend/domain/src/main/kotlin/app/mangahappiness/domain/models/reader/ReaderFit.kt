package app.mangahappiness.domain.models.reader

/** Fit to the page width (scrolling vertically) or to the whole screen. */
enum class ReaderFit(
    val wire: String,
) {
    WIDTH("width"),
    SCREEN("screen"),
    ;

    companion object {
        fun fromWire(value: String): ReaderFit =
            entries.firstOrNull { it.wire == value } ?: throw ReaderRuleViolation(ReaderRuleViolation.INVALID_FIT)
    }
}
