package app.mangahappiness.domain.models.tracker

/** The status of a work in the account's list, common to every provider. */
enum class TrackerListStatus(
    val wire: String,
) {
    READING("reading"),
    COMPLETED("completed"),
    ON_HOLD("on_hold"),
    DROPPED("dropped"),
    PLANNED("planned"),
    REREADING("rereading"),
    ;

    companion object {
        fun fromWire(value: String): TrackerListStatus =
            entries.firstOrNull { it.wire == value } ?: throw TrackerRuleViolation(TrackerRuleViolation.INVALID_ENTRY)
    }
}
