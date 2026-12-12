package app.mangahappiness.domain.models.library

/**
 * The scheduled check of one library work: the interval in use ([intervalDays], computed or
 * fixed), how it is chosen and when the work is next due. A work never checked is due now.
 */
data class WorkCheckSchedule(
    val libraryId: String,
    val mode: CheckIntervalMode = CheckIntervalMode.AUTO,
    val fixedDays: Int? = null,
    val intervalDays: Int? = null,
    val nextCheckAt: Long? = null,
) {
    init {
        if (mode == CheckIntervalMode.FIXED && (fixedDays == null || fixedDays !in 1..MAX_FIXED_DAYS)) {
            throw LibraryRuleViolation(LibraryRuleViolation.INVALID_AUTOMATION_SETTINGS)
        }
    }

    companion object {
        const val MAX_FIXED_DAYS = 365
    }
}
