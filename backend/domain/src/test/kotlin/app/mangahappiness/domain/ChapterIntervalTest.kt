package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.ChapterIntervalBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneOffset
import java.time.ZonedDateTime

class ChapterIntervalTest {
    private val zone = ZoneOffset.UTC
    private val now = ZonedDateTime.of(2026, 11, 27, 15, 0, 0, 0, zone)

    private fun day(offset: Long) = now.plusDays(offset).toInstant().toEpochMilli()

    private fun chapter(
        id: Int,
        uploaded: Long?,
        seen: Long = day(-100),
    ) = LibraryChapter(
        Chapter(
            SourceReference("toon", "c$id", """{"id":"c$id"}"""),
            "w",
            "Capítulo $id",
            "$id",
            uploaded?.let {
                java.time.Instant
                    .ofEpochMilli(it)
                    .toString()
            },
        ),
        seen,
        seen,
    )

    private fun due(
        next: Long,
        at: ZonedDateTime,
    ) = next <= ChapterIntervalBusinessService.window(at).last

    @Test
    fun `weekly releases are checked again near the seventh day`() {
        val chapters = (1..6).map { chapter(it, day(-1 - 7L * (6 - it))) }
        val interval = ChapterIntervalBusinessService.interval(chapters, zone)
        assertEquals(7, interval)
        val next = ChapterIntervalBusinessService.nextCheck(day(-1), interval, now, null)
        for (offset in 1L..5L) assertFalse(due(next, now.plusDays(offset)), "day $offset")
        assertTrue(due(next, now.plusDays(6)))
    }

    @Test
    fun `without release dates the first sightings decide, and without either seven days`() {
        val sightings = (1..4).map { chapter(it, null, day(-3L * it)) }
        assertEquals(3, ChapterIntervalBusinessService.interval(sightings, zone))
        val few = (1..2).map { chapter(it, null, day(-10)) }
        assertEquals(7, ChapterIntervalBusinessService.interval(few, zone))
    }

    @Test
    fun `the interval stays between one and twenty eight days`() {
        val daily = (1..5).map { chapter(it, day(-it.toLong()) + 3_600_000L * it) }
        assertEquals(1, ChapterIntervalBusinessService.interval(daily, zone))
        val rare = (1..4).map { chapter(it, day(-60L * it)) }
        assertEquals(28, ChapterIntervalBusinessService.interval(rare, zone))
    }

    @Test
    fun `a long hiatus doubles the interval`() {
        val next = ChapterIntervalBusinessService.nextCheck(day(-80), 7, now, null)
        // 80 days without news is more than 10 cycles of 7, so checks follow cycles of 14 days.
        assertEquals(
            now
                .toLocalDate()
                .minusDays(80)
                .atStartOfDay(zone)
                .plusDays(84)
                .toInstant()
                .toEpochMilli(),
            next,
        )
        val fixed = ChapterIntervalBusinessService.nextCheck(day(-80), 7, now, null, fixed = true)
        assertEquals(
            now
                .toLocalDate()
                .minusDays(80)
                .atStartOfDay(zone)
                .plusDays(84)
                .toInstant()
                .toEpochMilli(),
            fixed,
        )
        // A fixed interval never grows: three days after 80 days is tomorrow.
        val tomorrow = ChapterIntervalBusinessService.nextCheck(day(-80), 3, now, null, fixed = true)
        assertFalse(due(tomorrow, now))
        assertTrue(due(tomorrow, now.plusDays(1)))
    }

    @Test
    fun `a check planned inside the window is kept`() {
        val planned = day(0)
        assertEquals(planned, ChapterIntervalBusinessService.nextCheck(day(-1), 7, now, planned))
    }
}
