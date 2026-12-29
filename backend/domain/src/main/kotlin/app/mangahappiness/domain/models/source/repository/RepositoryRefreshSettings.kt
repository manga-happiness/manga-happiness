package app.mangahappiness.domain.models.source.repository

import app.mangahappiness.domain.models.library.LibraryRuleViolation

/**
 * How often every registered repository index is read again to find new sources and versions;
 * every 24 hours by default, [intervalHours] null turns the schedule off. Unless [updateSources] is
 * off, each scheduled run also updates the installed sources to the versions it finds.
 */
data class RepositoryRefreshSettings(
    val intervalHours: Int? = DEFAULT_INTERVAL,
    val updateSources: Boolean = true,
) {
    init {
        if (intervalHours != null && intervalHours !in INTERVALS) {
            throw LibraryRuleViolation(LibraryRuleViolation.INVALID_AUTOMATION_SETTINGS)
        }
    }

    /** Whether scheduled runs exist and update the installed sources. */
    val automaticUpdates: Boolean get() = intervalHours != null && updateSources

    companion object {
        const val DEFAULT_INTERVAL = 24
        val INTERVALS = setOf(6, 12, 24, 48, 72, 168)
    }
}
