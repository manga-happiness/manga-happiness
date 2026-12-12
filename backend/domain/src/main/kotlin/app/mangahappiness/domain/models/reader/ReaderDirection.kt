package app.mangahappiness.domain.models.reader

/** Paged reading direction: Western (left to right) or Japanese (right to left). */
enum class ReaderDirection(
    val wire: String,
) {
    LTR("ltr"),
    RTL("rtl"),
    ;

    companion object {
        fun fromWire(value: String): ReaderDirection =
            entries.firstOrNull { it.wire == value } ?: throw ReaderRuleViolation(ReaderRuleViolation.INVALID_DIRECTION)
    }
}
