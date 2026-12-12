package app.mangahappiness.domain.models.progress

/** A chapter the user opened: still reading with a position, read, or marked unread again. */
enum class ReadingState(
    val wire: String,
) {
    READING("reading"),
    READ("read"),
    UNREAD("unread"),
    ;

    companion object {
        fun fromWire(value: String): ReadingState =
            entries.firstOrNull { it.wire == value } ?: throw ReadingProgressRuleViolation(ReadingProgressRuleViolation.INVALID_STATE)
    }
}
