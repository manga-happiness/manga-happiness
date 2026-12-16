package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.library.ChapterCheckSettings
import app.mangahappiness.domain.models.library.CheckIntervalMode
import app.mangahappiness.domain.models.library.CheckSkipReason
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import app.mangahappiness.domain.models.library.WorkReadingSummary
import app.mangahappiness.domain.services.ChapterCheckSelectionBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

class ChapterCheckSelectionTest {
    private val today = LocalDate.of(2026, 12, 10)
    private val due = WorkCheckSchedule("w", predictedDate = today)
    private val followed = WorkReadingSummary(followers = 3, caughtUp = true, started = true)
    private val defaults = ChapterCheckSettings()

    private fun admits(
        schedule: WorkCheckSchedule = due,
        status: String? = "ongoing",
        reading: WorkReadingSummary = followed,
        settings: ChapterCheckSettings = defaults,
    ) = ChapterCheckSelectionBusinessService.admits(schedule, status, reading, settings, today)

    @Test
    fun `a due work followed by someone caught up is checked`() {
        assertTrue(admits())
    }

    @Test
    fun `a work not due or with checks off is never checked`() {
        assertFalse(admits(schedule = due.copy(predictedDate = today.plusDays(1))))
        assertFalse(admits(schedule = WorkCheckSchedule("w", CheckIntervalMode.DISABLED)))
    }

    @Test
    fun `every follower with unread chapters skips the work`() {
        assertFalse(admits(reading = followed.copy(caughtUp = false)))
        assertTrue(admits(reading = followed.copy(caughtUp = false), settings = defaults.copy(skipUnread = false)))
    }

    @Test
    fun `nobody started reading skips the work`() {
        assertFalse(admits(reading = followed.copy(started = false), settings = defaults.copy(skipUnread = false)))
        assertTrue(admits(reading = followed.copy(started = false), settings = defaults.copy(skipUnread = false, skipNotStarted = false)))
    }

    @Test
    fun `a work nobody follows is skipped by either reading option`() {
        assertFalse(admits(reading = WorkReadingSummary.NONE, settings = defaults.copy(skipUnread = false)))
        assertFalse(admits(reading = WorkReadingSummary.NONE, settings = defaults.copy(skipNotStarted = false)))
        assertTrue(admits(reading = WorkReadingSummary.NONE, settings = defaults.copy(skipUnread = false, skipNotStarted = false)))
    }

    @Test
    fun `completed cancelled and hiatus works are skipped unless their option is off`() {
        listOf(Manga.COMPLETED, Manga.CANCELLED, Manga.HIATUS).forEach { assertFalse(admits(status = it), it) }
        assertTrue(admits(status = Manga.COMPLETED, settings = defaults.copy(skipCompleted = false)))
        assertTrue(admits(status = Manga.CANCELLED, settings = defaults.copy(skipCancelled = false)))
        assertTrue(admits(status = Manga.HIATUS, settings = defaults.copy(skipHiatus = false)))
        assertTrue(admits(status = null))
        assertTrue(admits(status = "unknown"))
    }

    @Test
    fun `the first rule that leaves a work out names the reason`() {
        fun reason(
            schedule: WorkCheckSchedule = due,
            status: String? = "ongoing",
            reading: WorkReadingSummary = followed,
        ) = ChapterCheckSelectionBusinessService.skipReason(schedule, status, reading, defaults, today)

        assertNull(reason())
        assertEquals(CheckSkipReason.CHECKS_DISABLED, reason(schedule = WorkCheckSchedule("w", CheckIntervalMode.DISABLED)))
        assertEquals(CheckSkipReason.NOT_DUE, reason(schedule = due.copy(predictedDate = today.plusDays(1)), status = Manga.HIATUS))
        assertEquals(CheckSkipReason.STATUS_COMPLETED, reason(status = Manga.COMPLETED))
        assertEquals(CheckSkipReason.STATUS_CANCELLED, reason(status = Manga.CANCELLED))
        assertEquals(CheckSkipReason.STATUS_HIATUS, reason(status = Manga.HIATUS, reading = WorkReadingSummary.NONE))
        assertEquals(CheckSkipReason.UNREAD_CHAPTERS, reason(reading = followed.copy(caughtUp = false, started = false)))
        assertEquals(CheckSkipReason.NOT_STARTED, reason(reading = followed.copy(started = false)))
    }
}
