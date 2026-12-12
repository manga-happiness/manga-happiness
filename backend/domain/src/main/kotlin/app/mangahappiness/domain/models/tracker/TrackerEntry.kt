package app.mangahappiness.domain.models.tracker

import java.time.LocalDate

/**
 * A work in the account's list as the user edits it by hand: status, chapters read, a score from 1
 * to 10 (null: none) and the start and finish dates. [totalChapters] is the provider's chapter
 * count when it knows one. A manual edit may lower the counter; automatic synchronization never does.
 */
data class TrackerEntry(
    val status: TrackerListStatus,
    val chaptersRead: Int,
    val score: Int? = null,
    val startDate: LocalDate? = null,
    val finishDate: LocalDate? = null,
    val totalChapters: Int? = null,
) {
    init {
        val total = totalChapters
        if (chaptersRead < 0 || (total != null && chaptersRead > total) || (score != null && score !in 1..10) ||
            (startDate != null && finishDate != null && finishDate < startDate)
        ) {
            throw TrackerRuleViolation(TrackerRuleViolation.INVALID_ENTRY)
        }
    }
}
