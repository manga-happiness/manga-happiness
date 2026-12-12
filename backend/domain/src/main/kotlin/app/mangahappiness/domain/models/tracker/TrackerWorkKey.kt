package app.mangahappiness.domain.models.tracker

/**
 * The work a link belongs to: the library entry while the work is in the library, which survives
 * migration and detachment, otherwise the source and upstream work id of a work opened from search.
 */
sealed interface TrackerWorkKey {
    data class Library(
        val libraryId: String,
    ) : TrackerWorkKey {
        init {
            if (libraryId.isBlank()) throw TrackerRuleViolation(TrackerRuleViolation.INVALID_WORK)
        }
    }

    data class Source(
        val sourceId: String,
        val mangaId: String,
    ) : TrackerWorkKey {
        init {
            if (sourceId.isBlank() || mangaId.isBlank()) throw TrackerRuleViolation(TrackerRuleViolation.INVALID_WORK)
        }
    }
}
