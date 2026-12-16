package app.mangahappiness.domain.models.library

import java.time.LocalDate

/**
 * The automatic update of one library work: the interval in use ([intervalDays], computed or
 * fixed), how it is chosen and the calendar day its next chapter is expected ([predictedDate]). A
 * work is due from that day on; one with checks turned off has no predicted date.
 */
data class WorkCheckSchedule(
    val libraryId: String,
    val mode: CheckIntervalMode = CheckIntervalMode.AUTO,
    val fixedDays: Int? = null,
    val intervalDays: Int? = null,
    val predictedDate: LocalDate? = null,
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
