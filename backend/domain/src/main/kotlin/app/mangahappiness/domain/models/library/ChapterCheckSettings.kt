package app.mangahappiness.domain.models.library

/** How often the scheduled chapter check runs; every 24 hours by default, [intervalHours] null turns it off. */
data class ChapterCheckSettings(
    val intervalHours: Int? = DEFAULT_INTERVAL,
) {
    init {
        if (intervalHours != null && intervalHours !in INTERVALS) {
            throw LibraryRuleViolation(LibraryRuleViolation.INVALID_AUTOMATION_SETTINGS)
        }
    }

    val enabled: Boolean get() = intervalHours != null

    companion object {
        const val DEFAULT_INTERVAL = 24
        val INTERVALS = setOf(12, 24, 48, 72, 168)
    }
}
