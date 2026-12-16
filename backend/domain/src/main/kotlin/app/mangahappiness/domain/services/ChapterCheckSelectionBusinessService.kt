package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.library.ChapterCheckSettings
import app.mangahappiness.domain.models.library.CheckIntervalMode
import app.mangahappiness.domain.models.library.CheckSkipReason
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import app.mangahappiness.domain.models.library.WorkReadingSummary
import java.time.LocalDate

/**
 * Which works a library run (automatic or **Verificar agora**) checks, besides the category rule:
 * works due on [today] that no option of [settings] skips. Without followers, both reading options
 * skip the work.
 */
object ChapterCheckSelectionBusinessService {
    fun admits(
        schedule: WorkCheckSchedule,
        status: String?,
        reading: WorkReadingSummary,
        settings: ChapterCheckSettings,
        today: LocalDate,
    ): Boolean = skipReason(schedule, status, reading, settings, today) == null

    /** Why the work is left out of the run, the first rule that does it, or null when it is checked. */
    fun skipReason(
        schedule: WorkCheckSchedule,
        status: String?,
        reading: WorkReadingSummary,
        settings: ChapterCheckSettings,
        today: LocalDate,
    ): CheckSkipReason? =
        when {
            schedule.mode == CheckIntervalMode.DISABLED -> CheckSkipReason.CHECKS_DISABLED
            !ChapterIntervalBusinessService.eligible(schedule, today) -> CheckSkipReason.NOT_DUE
            settings.skipsStatus(status) -> statusReason(status)
            settings.skipUnread && !reading.caughtUp -> CheckSkipReason.UNREAD_CHAPTERS
            settings.skipNotStarted && !reading.started -> CheckSkipReason.NOT_STARTED
            else -> null
        }

    private fun statusReason(status: String?): CheckSkipReason =
        when (status) {
            Manga.COMPLETED -> CheckSkipReason.STATUS_COMPLETED
            Manga.CANCELLED -> CheckSkipReason.STATUS_CANCELLED
            else -> CheckSkipReason.STATUS_HIATUS
        }
}
