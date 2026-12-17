package app.mangahappiness.domain.models.tracker

/**
 * How often a connection synchronizes every linked work of its owner's personal library both ways,
 * the side that is behind moving forward. [hours] is the stored period, zero when it is off.
 */
enum class TrackerLibrarySync(
    val wire: String,
    val hours: Int,
) {
    OFF("off", 0),
    EVERY_12_HOURS("every-12-hours", 12),
    EVERY_24_HOURS("every-24-hours", 24),
    ;

    val periodMillis: Long get() = hours * 3_600_000L

    companion object {
        fun fromWire(value: String): TrackerLibrarySync =
            entries.firstOrNull { it.wire == value } ?: throw TrackerRuleViolation(TrackerRuleViolation.INVALID_LIBRARY_SYNC)

        fun fromHours(value: Int): TrackerLibrarySync =
            entries.firstOrNull { it.hours == value } ?: throw TrackerRuleViolation(TrackerRuleViolation.INVALID_LIBRARY_SYNC)
    }
}
