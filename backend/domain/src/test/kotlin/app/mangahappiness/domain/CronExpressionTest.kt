package app.mangahappiness.domain

import app.mangahappiness.domain.models.library.ChapterCheckSettings
import app.mangahappiness.domain.models.library.CronExpression
import app.mangahappiness.domain.models.library.LibraryRuleViolation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

class CronExpressionTest {
    private val utc = ZoneOffset.UTC

    private fun at(
        text: String,
        zone: ZoneId = utc,
    ) = ZonedDateTime.parse(text).withZoneSameLocal(zone)

    private fun violation(cron: String) = assertThrows<LibraryRuleViolation> { ChapterCheckSettings(cron = cron) }.code

    @Test
    fun `every twelve hours fires at midnight and noon`() {
        val cron = CronExpression.parse("0 */12 * * *")
        assertEquals(at("2026-12-10T12:00:00Z"), cron.next(at("2026-12-10T10:00:00Z")))
        assertEquals(at("2026-12-11T00:00:00Z"), cron.next(at("2026-12-10T12:00:00Z")))
        assertEquals(at("2026-12-10T00:00:00Z"), cron.previous(at("2026-12-10T11:59:00Z")))
        assertEquals(at("2026-12-10T12:00:00Z"), cron.previous(at("2026-12-10T12:00:00Z")))
    }

    @Test
    fun `lists ranges steps and names are read`() {
        val cron = CronExpression.parse("15,45 9-17/4 * JAN-mar mon-fri")
        assertEquals(listOf("09:15", "09:45", "13:15", "13:45", "17:15", "17:45"), cron.timesOfDay.map { it.toString() })
        assertTrue(cron.matches(LocalDate.of(2026, 3, 2)))
        assertFalse(cron.matches(LocalDate.of(2026, 3, 1)))
        assertFalse(cron.matches(LocalDate.of(2026, 4, 1)))
        assertTrue(CronExpression.parse("0 0 * * 7").matches(LocalDate.of(2026, 12, 13)))
    }

    @Test
    fun `restricted day of month and day of week match either`() {
        val cron = CronExpression.parse("0 0 1 * 1")
        assertTrue(cron.matches(LocalDate.of(2026, 12, 1)))
        assertTrue(cron.matches(LocalDate.of(2026, 12, 7)))
        assertFalse(cron.matches(LocalDate.of(2026, 12, 8)))
        assertTrue(CronExpression.parse("0 0 1 * *").matches(LocalDate.of(2026, 12, 1)))
        assertFalse(CronExpression.parse("0 0 1 * *").matches(LocalDate.of(2026, 12, 7)))
    }

    @Test
    fun `month ends and leap days are crossed`() {
        assertEquals(at("2027-01-31T00:00:00Z"), CronExpression.parse("0 0 31 * *").next(at("2026-12-31T00:00:00Z")))
        assertEquals(at("2028-02-29T06:00:00Z"), CronExpression.parse("0 6 29 2 *").next(at("2026-12-10T00:00:00Z")))
        assertNull(CronExpression.parse("0 0 30 2 *").next(at("2026-12-10T00:00:00Z")))
    }

    @Test
    fun `a time skipped by daylight saving fires right after the gap`() {
        val zone = ZoneId.of("America/New_York")
        val next = CronExpression.parse("30 2 * * *").next(ZonedDateTime.of(2026, 3, 8, 0, 0, 0, 0, zone))
        assertEquals(ZonedDateTime.of(2026, 3, 8, 3, 30, 0, 0, zone).toInstant(), next?.toInstant())
    }

    @Test
    fun `malformed expressions are refused`() {
        listOf(
            "",
            "0 */12 * *",
            "0 25 * * *",
            "60 * * * *",
            "0 0 0 * *",
            "0 0 * 13 *",
            "*/0 * * * *",
            "5-1 * * * *",
            "a * * * *",
            "0 0 * * 8",
        ).forEach { assertEquals(LibraryRuleViolation.INVALID_CRON, violation(it), it) }
    }

    @Test
    fun `an expression that never fires is refused`() {
        assertEquals(LibraryRuleViolation.CRON_NEVER_FIRES, violation("0 0 30 2 *"))
    }

    @Test
    fun `expressions may fire as often as every minute`() {
        assertEquals(1, ChapterCheckSettings.MIN_GAP_MINUTES)
        assertEquals(1, CronExpression.parse("* * * * *").shortestGapMinutes())
        assertEquals(15, CronExpression.parse("0,45 * * * *").shortestGapMinutes())
        assertEquals(20, CronExpression.parse("10,50 0,23 * * *").shortestGapMinutes())
        assertEquals(60, CronExpression.parse("0 0,23 * * *").shortestGapMinutes())
        ChapterCheckSettings(cron = "* * * * *")
        ChapterCheckSettings(cron = "0,45 * * * *")
        ChapterCheckSettings(cron = "*/30 * * * *")
        ChapterCheckSettings(cron = "0 0 * * 1")
        ChapterCheckSettings()
    }
}
