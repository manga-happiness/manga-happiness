/*
 * Adapted from Komikku's FetchInterval
 * (https://github.com/komikku-app/komikku/blob/290267dd4c99f5b46812240fb0e4bc6b3ee8c562/domain/src/main/java/tachiyomi/domain/manga/interactor/FetchInterval.kt),
 * Copyright Komikku and Tachiyomi contributors, Apache License 2.0
 * (LICENSES/Komikku-Apache-2.0.txt).
 *
 * Modified for Manga Happiness: a pure function over the durable chapter list and the release date
 * stored for each chapter (informed by the source, else the day the chapter was first listed); the
 * median gap between the 5 latest releases, at least one day and without a maximum; a predicted
 * calendar day instead of a check window, with no grace period and no growth during a hiatus; a
 * fixed interval chosen by an administrator instead of a negative interval, and no Android
 * preferences.
 */
package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.library.CheckIntervalMode
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** When a library work is expected to release its next chapter, and whether it is due. */
object ChapterIntervalBusinessService {
    const val DEFAULT_INTERVAL = 7
    const val CONSIDERED_RELEASES = 5
    private const val MIN_INTERVAL = 1

    /**
     * Plans [schedule] from the durable [chapters]: the interval in use and the predicted date, the
     * latest release plus that interval. A work with checks turned off has no predicted date.
     */
    fun plan(
        schedule: WorkCheckSchedule,
        chapters: List<LibraryChapter>,
        zone: ZoneId,
    ): WorkCheckSchedule {
        if (schedule.mode == CheckIntervalMode.DISABLED) return schedule.copy(predictedDate = null)
        val interval = if (schedule.mode == CheckIntervalMode.FIXED) checkNotNull(schedule.fixedDays) else interval(chapters, zone)
        val latest = releases(chapters, zone).firstOrNull()
        return schedule.copy(intervalDays = interval, predictedDate = latest?.plusDays(interval.toLong()))
    }

    /** Whether a work planned as [schedule] is due on [today]: its predicted date is today or earlier. */
    fun eligible(
        schedule: WorkCheckSchedule,
        today: LocalDate,
    ): Boolean = schedule.mode != CheckIntervalMode.DISABLED && schedule.predictedDate?.let { !it.isAfter(today) } == true

    /**
     * The interval in days between releases of a work: the median gap between its
     * [CONSIDERED_RELEASES] latest chapters by release date (the lower middle value for an even
     * count), at least one day; [DEFAULT_INTERVAL] with fewer than two chapters.
     */
    fun interval(
        chapters: List<LibraryChapter>,
        zone: ZoneId,
    ): Int {
        val latest = releases(chapters, zone).take(CONSIDERED_RELEASES)
        if (latest.size < 2) return DEFAULT_INTERVAL
        val gaps = latest.windowed(2).map { ChronoUnit.DAYS.between(it[1], it[0]) }.sorted()
        return gaps[(gaps.size - 1) / 2].toInt().coerceAtLeast(MIN_INTERVAL)
    }

    /**
     * The release dates of the chapters not replaced by a repost, newest first, ties in source order.
     * A local chapter was never released by the source, so it takes no part.
     */
    private fun releases(
        chapters: List<LibraryChapter>,
        zone: ZoneId,
    ): List<LocalDate> =
        chapters
            .filterNot { it.superseded || it.local }
            .map { ChapterReleaseBusinessService.of(it, zone) }
            .sortedDescending()
}
