package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.library.LibraryChapter
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The release date of library chapters: the date the source informed, else the day it was first listed. */
object ChapterReleaseBusinessService {
    /**
     * The release day of a chapter whose source informed [uploadedAt] (an ISO instant or an ISO
     * date) and that was first listed at [firstSeenAt], both seen in [zone].
     */
    fun releaseDate(
        uploadedAt: String?,
        firstSeenAt: Long,
        zone: ZoneId,
    ): LocalDate = informed(uploadedAt, zone) ?: Instant.ofEpochMilli(firstSeenAt).atZone(zone).toLocalDate()

    /** The stored release date of [chapter], or the one its source data gives when it has none yet. */
    fun of(
        chapter: LibraryChapter,
        zone: ZoneId,
    ): LocalDate = chapter.releaseDate ?: releaseDate(chapter.chapter.uploadedAt, chapter.firstSeenAt, zone)

    private fun informed(
        value: String?,
        zone: ZoneId,
    ): LocalDate? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        runCatching { Instant.parse(text) }.getOrNull()?.let { instant ->
            return instant.takeIf { it.toEpochMilli() > 0 }?.atZone(zone)?.toLocalDate()
        }
        return runCatching { LocalDate.parse(text) }.getOrNull()?.takeIf { it.year > 1970 }
    }
}
