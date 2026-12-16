package app.mangahappiness.domain.models.library

import app.mangahappiness.domain.models.catalog.Manga
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * The automatic updates of the server library: on a [cron] expression (every 12 hours by default)
 * unless [enabled] is off, and which works they skip. The expression is kept while the updates are
 * off and must fire, at least [MIN_GAP_MINUTES] apart (every minute is allowed).
 */
data class ChapterCheckSettings(
    val enabled: Boolean = true,
    val cron: String = DEFAULT_CRON,
    val skipUnread: Boolean = true,
    val skipNotStarted: Boolean = true,
    val skipCompleted: Boolean = true,
    val skipCancelled: Boolean = true,
    val skipHiatus: Boolean = true,
) {
    /** The parsed [cron]. */
    val expression: CronExpression = CronExpression.parse(cron)

    init {
        if (expression.next(REFERENCE) == null) throw LibraryRuleViolation(LibraryRuleViolation.CRON_NEVER_FIRES)
        if (expression.shortestGapMinutes() < MIN_GAP_MINUTES) throw LibraryRuleViolation(LibraryRuleViolation.CRON_TOO_FREQUENT)
    }

    /** Whether a work the source reports with [status] is skipped. */
    fun skipsStatus(status: String?): Boolean =
        when (status) {
            Manga.COMPLETED -> skipCompleted
            Manga.CANCELLED -> skipCancelled
            Manga.HIATUS -> skipHiatus
            else -> false
        }

    companion object {
        const val DEFAULT_CRON = "0 */12 * * *"
        const val MIN_GAP_MINUTES = 1
        private val REFERENCE: ZonedDateTime = ZonedDateTime.of(2024, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC)
    }
}
