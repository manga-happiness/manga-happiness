package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.library.CheckIntervalMode
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.ChapterIntervalBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneOffset

class ChapterIntervalTest {
    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 10)

    private fun chapter(
        id: Int,
        released: LocalDate,
        supersededBy: String? = null,
    ) = LibraryChapter(
        Chapter(SourceReference("toon", "c$id", """{"id":"c$id"}"""), "w", "Capítulo $id", "$id"),
        0,
        0,
        supersededBy = supersededBy,
        releaseDate = released,
    )

    /** Chapters released [gaps] days apart, newest first, the latest on [latest]. */
    private fun released(
        latest: LocalDate,
        vararg gaps: Long,
    ): List<LibraryChapter> {
        var day = latest
        val days = mutableListOf(day)
        gaps.forEach {
            day = day.minusDays(it)
            days += day
        }
        return days.mapIndexed { index, date -> chapter(100 - index, date) }
    }

    private fun plan(
        chapters: List<LibraryChapter>,
        schedule: WorkCheckSchedule = WorkCheckSchedule("w"),
    ) = ChapterIntervalBusinessService.plan(schedule, chapters, zone)

    @Test
    fun `weekly releases are predicted a week after the latest`() {
        val schedule = plan(released(today, 7, 7, 7, 7))
        assertEquals(7, schedule.intervalDays)
        assertEquals(LocalDate.of(2026, 12, 17), schedule.predictedDate)
    }

    @Test
    fun `the median of mixed gaps uses the lower middle value`() {
        assertEquals(7, ChapterIntervalBusinessService.interval(released(today, 3, 7, 7, 30), zone))
        assertEquals(7, ChapterIntervalBusinessService.interval(released(today, 5, 7, 14, 20), zone))
    }

    @Test
    fun `only the five latest releases count`() {
        assertEquals(2, ChapterIntervalBusinessService.interval(released(today, 2, 2, 2, 2, 60, 60, 60), zone))
    }

    @Test
    fun `a batch released on one day is at least one day apart`() {
        assertEquals(1, ChapterIntervalBusinessService.interval(released(today, 0, 0, 0, 0), zone))
    }

    @Test
    fun `there is no maximum interval`() {
        assertEquals(90, ChapterIntervalBusinessService.interval(released(today, 90, 90, 90, 90), zone))
        assertEquals(365, ChapterIntervalBusinessService.interval(released(today, 365, 365), zone))
    }

    @Test
    fun `a work with one chapter waits seven days`() {
        val schedule = plan(listOf(chapter(1, today)))
        assertEquals(7, schedule.intervalDays)
        assertEquals(today.plusDays(7), schedule.predictedDate)
    }

    @Test
    fun `chapters replaced by a repost are left out`() {
        val chapters = released(today, 7, 7) + chapter(1, today.minusDays(1), supersededBy = "c100")
        assertEquals(7, ChapterIntervalBusinessService.interval(chapters, zone))
    }

    @Test
    fun `a fixed interval counts from the latest release`() {
        val schedule = plan(released(today, 7, 7), WorkCheckSchedule("w", CheckIntervalMode.FIXED, 3))
        assertEquals(3, schedule.intervalDays)
        assertEquals(today.plusDays(3), schedule.predictedDate)
    }

    @Test
    fun `a work with checks turned off has no predicted date and is never due`() {
        val schedule = plan(released(today, 7), WorkCheckSchedule("w", CheckIntervalMode.DISABLED, predictedDate = today))
        assertNull(schedule.predictedDate)
        assertFalse(ChapterIntervalBusinessService.eligible(schedule, today.plusDays(30)))
    }

    @Test
    fun `a work is due from its predicted date on and stays due`() {
        val schedule = WorkCheckSchedule("w", predictedDate = today)
        assertFalse(ChapterIntervalBusinessService.eligible(schedule, today.minusDays(1)))
        assertTrue(ChapterIntervalBusinessService.eligible(schedule, today))
        assertTrue(ChapterIntervalBusinessService.eligible(schedule, today.plusDays(40)))
    }

    @Test
    fun `a new chapter moves the forecast and a check without news does not`() {
        val before = plan(released(today.minusDays(7), 7, 7, 7, 7))
        assertEquals(today, before.predictedDate)
        assertEquals(before, plan(released(today.minusDays(7), 7, 7, 7, 7), before))
        val after = plan(listOf(chapter(200, today.plusDays(2))) + released(today.minusDays(7), 7, 7, 7, 7), before)
        assertEquals(today.plusDays(2).plusDays(7), after.predictedDate)
    }
}
