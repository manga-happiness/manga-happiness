package app.mangahappiness.domain.models.library

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * A five-field Unix cron expression (minute, hour, day of month, month, day of week) read in a time
 * zone. Fields accept `*`, numbers, month and weekday names, lists, ranges and steps; day of week 7
 * is Sunday like 0. When both day fields are restricted, a day matches either of them, as in the
 * classic cron; otherwise both must match. A time that does not exist on a day (a clock moved
 * forward) fires at the first instant after the gap.
 */
class CronExpression private constructor(
    val text: String,
    private val minutes: Set<Int>,
    private val hours: Set<Int>,
    private val daysOfMonth: Set<Int>,
    private val months: Set<Int>,
    private val daysOfWeek: Set<Int>,
    private val anyDayOfMonth: Boolean,
    private val anyDayOfWeek: Boolean,
) {
    /** The times of day it fires at, earliest first. */
    val timesOfDay: List<LocalTime> =
        hours.sorted().flatMap { hour -> minutes.sorted().map { minute -> LocalTime.of(hour, minute) } }

    /** Whether it fires on [day]. */
    fun matches(day: LocalDate): Boolean {
        if (day.monthValue !in months) return false
        val dom = day.dayOfMonth in daysOfMonth
        val dow = day.dayOfWeek.value % 7 in daysOfWeek
        return when {
            anyDayOfMonth && anyDayOfWeek -> true
            anyDayOfMonth -> dow
            anyDayOfWeek -> dom
            else -> dom || dow
        }
    }

    /** The first firing strictly after [instant], or null when none comes within [HORIZON_DAYS]. */
    fun next(instant: ZonedDateTime): ZonedDateTime? {
        val zone = instant.zone
        var day = instant.toLocalDate()
        repeat(HORIZON_DAYS) {
            if (matches(day)) {
                timesOfDay.firstNotNullOfOrNull { time -> at(day, time, zone).takeIf { it.isAfter(instant) } }?.let { return it }
            }
            day = day.plusDays(1)
        }
        return null
    }

    /** The last firing at or before [instant], or null when none came within [HORIZON_DAYS]. */
    fun previous(instant: ZonedDateTime): ZonedDateTime? {
        val zone = instant.zone
        var day = instant.toLocalDate()
        repeat(HORIZON_DAYS) {
            if (matches(day)) {
                timesOfDay
                    .asReversed()
                    .firstNotNullOfOrNull { time -> at(day, time, zone).takeIf { !it.isAfter(instant) } }
                    ?.let { return it }
            }
            day = day.minusDays(1)
        }
        return null
    }

    /**
     * The shortest gap in minutes between two consecutive firings, counting the turn from the last
     * time of one day to the first time of the next as if both days fired.
     */
    fun shortestGapMinutes(): Int {
        val times = timesOfDay.map { it.toSecondOfDay() / SECONDS_PER_MINUTE }
        val within = times.windowed(2).minOfOrNull { it[1] - it[0] } ?: MINUTES_PER_DAY
        val across = MINUTES_PER_DAY - times.last() + times.first()
        return minOf(within, across)
    }

    override fun equals(other: Any?): Boolean = other is CronExpression && other.text == text

    override fun hashCode(): Int = text.hashCode()

    override fun toString(): String = text

    companion object {
        /** Eight years cover every day of month and weekday combination, 29 February included. */
        const val HORIZON_DAYS = 366 * 8
        private const val SECONDS_PER_MINUTE = 60
        private const val MINUTES_PER_DAY = 1440
        private val MONTHS = listOf("JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC")
        private val WEEKDAYS = listOf("SUN", "MON", "TUE", "WED", "THU", "FRI", "SAT")

        /** Reads [value]; a malformed expression is [LibraryRuleViolation.INVALID_CRON]. */
        fun parse(value: String): CronExpression {
            val text = value.trim().split(Regex("\\s+")).joinToString(" ")
            val fields = text.split(" ")
            if (fields.size != 5) throw LibraryRuleViolation(LibraryRuleViolation.INVALID_CRON)
            val (minute, hour, dom, month, dow) = fields
            return CronExpression(
                text,
                field(minute, 0, 59),
                field(hour, 0, 23),
                field(dom, 1, 31),
                field(month, 1, 12, MONTHS, 1),
                field(dow, 0, 7, WEEKDAYS, 0).map { it % 7 }.toSet(),
                dom.startsWith("*"),
                dow.startsWith("*"),
            )
        }

        private fun at(
            day: LocalDate,
            time: LocalTime,
            zone: ZoneId,
        ): ZonedDateTime = ZonedDateTime.ofLocal(LocalDateTime.of(day, time), zone, null)

        private fun field(
            text: String,
            min: Int,
            max: Int,
            names: List<String> = emptyList(),
            firstName: Int = 0,
        ): Set<Int> {
            if (text.isEmpty()) throw LibraryRuleViolation(LibraryRuleViolation.INVALID_CRON)
            val values = sortedSetOf<Int>()
            for (part in text.split(",")) {
                if (part.isEmpty()) throw LibraryRuleViolation(LibraryRuleViolation.INVALID_CRON)
                val pieces = part.split("/")
                if (pieces.size > 2) throw LibraryRuleViolation(LibraryRuleViolation.INVALID_CRON)
                val step =
                    pieces.getOrNull(1)?.let {
                        it.toIntOrNull()?.takeIf { step -> step > 0 }
                            ?: throw LibraryRuleViolation(LibraryRuleViolation.INVALID_CRON)
                    }
                        ?: 1
                val range = pieces[0]
                val (from, to) =
                    when {
                        range == "*" -> {
                            min to max
                        }

                        "-" in range -> {
                            val bounds = range.split("-")
                            if (bounds.size != 2) throw LibraryRuleViolation(LibraryRuleViolation.INVALID_CRON)
                            value(bounds[0], min, max, names, firstName) to value(bounds[1], min, max, names, firstName)
                        }

                        else -> {
                            value(range, min, max, names, firstName).let { if (pieces.size == 2) it to max else it to it }
                        }
                    }
                if (from > to) throw LibraryRuleViolation(LibraryRuleViolation.INVALID_CRON)
                (from..to step step).forEach(values::add)
            }
            return values
        }

        private fun value(
            text: String,
            min: Int,
            max: Int,
            names: List<String>,
            firstName: Int,
        ): Int {
            val named = names.indexOf(text.uppercase()).takeIf { it >= 0 }?.let { it + firstName }
            val number =
                named ?: text.takeIf { it.all(Char::isDigit) }?.toIntOrNull()
                    ?: throw LibraryRuleViolation(LibraryRuleViolation.INVALID_CRON)
            if (number !in min..max) throw LibraryRuleViolation(LibraryRuleViolation.INVALID_CRON)
            return number
        }
    }
}
