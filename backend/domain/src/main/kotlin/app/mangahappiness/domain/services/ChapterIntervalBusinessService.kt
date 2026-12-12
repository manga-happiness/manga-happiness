/*
 * Adapted from Komikku's FetchInterval
 * (https://github.com/komikku-app/komikku/blob/290267dd4c99f5b46812240fb0e4bc6b3ee8c562/domain/src/main/java/tachiyomi/domain/manga/interactor/FetchInterval.kt),
 * Copyright Komikku and Tachiyomi contributors, Apache License 2.0
 * (LICENSES/Komikku-Apache-2.0.txt).
 *
 * Modified for Manga Happiness: a pure function over the durable chapter list (release dates
 * informed by the source, else the first time each chapter was seen), an explicit clock and zone,
 * a fixed interval chosen by a curator instead of a negative interval, the doubled interval used for
 * both the cycle and the next date (so a long hiatus really spaces the checks), and no Android
 * preferences.
 */
package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.library.CheckIntervalMode
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/** When a library work is due for its next scheduled chapter check. */
object ChapterIntervalBusinessService {
    const val MAX_INTERVAL = 28
    const val DEFAULT_INTERVAL = 7
    private const val GRACE_PERIOD = 1L
    private const val INCREASE_WHEN_OVER = 10

    /** Plans from the durable chapter list, both at admission and after a check. */
    fun plan(
        schedule: WorkCheckSchedule,
        chapters: List<LibraryChapter>,
        now: ZonedDateTime,
    ): WorkCheckSchedule {
        if (schedule.mode == CheckIntervalMode.DISABLED) return schedule.copy(nextCheckAt = null)
        val fixed = schedule.mode == CheckIntervalMode.FIXED
        val interval = if (fixed) checkNotNull(schedule.fixedDays) else interval(chapters, now.zone)
        val lastUpdate = chapters.maxOfOrNull { it.firstSeenAt }
        val next = nextCheck(lastUpdate, interval, now, planned = null, fixed = fixed)
        return schedule.copy(intervalDays = interval, nextCheckAt = next)
    }

    /** The check window around [now]: one day of grace before and after today. */
    fun window(now: ZonedDateTime): LongRange {
        val today = now.toLocalDate().atStartOfDay(now.zone)
        val lower = today.minusDays(GRACE_PERIOD).toInstant().toEpochMilli()
        val upper = today.plusDays(GRACE_PERIOD).toInstant().toEpochMilli() - 1
        return lower..upper
    }

    /**
     * The interval in days between releases of a work: the median gap between its 3 to 10 latest
     * distinct release days, else between the days its latest chapters were first seen, else
     * [DEFAULT_INTERVAL]; always between 1 and [MAX_INTERVAL].
     */
    fun interval(
        chapters: List<LibraryChapter>,
        zone: ZoneId,
    ): Int {
        val window = if (chapters.size <= 8) 3 else 10
        val uploads =
            chapters
                .mapNotNull { uploaded(it.chapter.uploadedAt) }
                .let { days(it, zone, window) }
        val sightings = days(chapters.map { it.firstSeenAt }, zone, window)
        val interval =
            when {
                uploads.size >= 3 -> median(uploads)
                sightings.size >= 3 -> median(sightings)
                else -> DEFAULT_INTERVAL
            }
        return interval.coerceIn(1, MAX_INTERVAL)
    }

    /**
     * The next check of a work whose chapter list last changed at [lastUpdate]. A check already
     * planned inside the current [window] is kept. A work that went more than 10 cycles without
     * news is checked on a doubled interval, up to [MAX_INTERVAL]; a [fixed] interval never grows.
     */
    fun nextCheck(
        lastUpdate: Long?,
        interval: Int,
        now: ZonedDateTime,
        planned: Long?,
        window: LongRange = window(now),
        fixed: Boolean = false,
    ): Long {
        if (planned != null && planned in window.first..window.last + 1) return planned
        val latest =
            ZonedDateTime
                .ofInstant(if (lastUpdate != null && lastUpdate > 0) Instant.ofEpochMilli(lastUpdate) else now.toInstant(), now.zone)
                .toLocalDate()
                .atStartOfDay(now.zone)
        val since = ChronoUnit.DAYS.between(latest, now).toInt()
        val effective = if (fixed) interval else increased(interval, since)
        val cycle = since.floorDiv(effective)
        return latest.plusDays((cycle + 1L) * effective).toInstant().toEpochMilli()
    }

    private fun increased(
        delta: Int,
        since: Int,
    ): Int {
        if (delta >= MAX_INTERVAL) return MAX_INTERVAL
        val cycle = since.floorDiv(delta) + 1
        return if (cycle > INCREASE_WHEN_OVER) increased(delta * 2, since) else delta
    }

    private fun days(
        instants: List<Long>,
        zone: ZoneId,
        window: Int,
    ) = instants
        .sortedDescending()
        .map { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        .distinct()
        .take(window)

    private fun median(days: List<java.time.LocalDate>): Int {
        val ranges = days.windowed(2).map { ChronoUnit.DAYS.between(it[1], it[0]) }.sorted()
        return ranges[(ranges.size - 1) / 2].toInt()
    }

    private fun uploaded(value: String?): Long? =
        value?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }?.takeIf { it > 0 }
}
