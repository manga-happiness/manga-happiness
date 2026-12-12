package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.tracker.AggregateSyncPlan
import app.mangahappiness.domain.models.tracker.ManualCountPlan
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Progress reconciliation with trackers that keep one chapter counter per work, after Komikku's
 * `SyncChapterProgressWithTrack`: the side that is behind moves forward, nothing is ever lowered
 * automatically, and numbering that cannot be trusted changes nothing. Only the user's own manual
 * actions (an unread mark, a counter edited in the dialog) lower a side.
 */
object TrackerSyncBusinessService {
    /**
     * The local value is the last number of the leading run of read chapters in reading order; the
     * run stops at the first chapter that is not read or has no number. A remote counter behind it
     * is raised to its integer part. A remote counter ahead marks read the unread chapters up to it,
     * stopping at the first chapter without a number. Chapter numbers that go back in the source
     * order (a numbering restart) make the whole plan ambiguous.
     */
    fun aggregate(
        chapters: List<Chapter>,
        progress: Map<ChapterIdentity, ChapterProgress>,
        remote: Int,
    ): AggregateSyncPlan {
        if (restarted(chapters)) return AggregateSyncPlan(0, ambiguous = true)
        val ordered = ReaderChapterOrderBusinessService.ordered(chapters)
        val read = { chapter: Chapter -> progress[ReadingProgressBusinessService.identity(chapter)]?.read == true }
        var leading: BigDecimal? = null
        for (chapter in ordered) {
            val number = ReadingProgressBusinessService.number(chapter) ?: break
            if (!read(chapter)) break
            leading = number
        }
        val local = leading?.setScale(0, RoundingMode.FLOOR)?.toInt()?.coerceAtLeast(0) ?: 0
        if (local > remote) return AggregateSyncPlan(local, send = local)
        if (remote > local) {
            val limit = BigDecimal(remote)
            val marks = mutableListOf<ChapterIdentity>()
            for (chapter in ordered) {
                val number = ReadingProgressBusinessService.number(chapter) ?: break
                if (number > limit) continue
                if (!read(chapter)) marks += ReadingProgressBusinessService.identity(chapter)
            }
            return AggregateSyncPlan(local, markRead = marks)
        }
        return AggregateSyncPlan(local)
    }

    /**
     * A counter the user set by hand: numbered chapters up to it are read, numbered chapters after it
     * are not. Null when the numbering restarts, so nothing local changes.
     */
    fun manual(
        chapters: List<Chapter>,
        progress: Map<ChapterIdentity, ChapterProgress>,
        count: Int,
    ): ManualCountPlan? {
        if (restarted(chapters)) return null
        val limit = BigDecimal(count)
        val read = mutableListOf<ChapterIdentity>()
        val unread = mutableListOf<ChapterIdentity>()
        for (chapter in chapters) {
            val number = ReadingProgressBusinessService.number(chapter) ?: continue
            val identity = ReadingProgressBusinessService.identity(chapter)
            val isRead = progress[identity]?.read == true
            if (number <= limit && !isRead) read += identity
            if (number > limit && isRead) unread += identity
        }
        return ManualCountPlan(read, unread)
    }

    /**
     * The counter whose last chapter is [chapter]: its number when it is a whole number of at least
     * one. Marking that chapter unread by hand lowers a counter at exactly this value by one; a
     * counter beyond it does not mean the chapter is still the last one read, so it stays. Null for a
     * decimal or missing number and with a numbering restart, where an unread mark sends nothing.
     */
    fun counterOf(
        chapters: List<Chapter>,
        chapter: Chapter,
    ): Int? {
        if (restarted(chapters)) return null
        val number = ReadingProgressBusinessService.number(chapter)?.stripTrailingZeros() ?: return null
        if (number.scale() > 0 || number < BigDecimal.ONE) return null
        return number.toInt()
    }

    /** True when a numbered chapter comes before a lower number in the source's own reading order. */
    fun restarted(chapters: List<Chapter>): Boolean {
        var highest: BigDecimal? = null
        for (chapter in chapters.asReversed()) {
            val number = ReadingProgressBusinessService.number(chapter) ?: continue
            if (highest != null && number < highest) return true
            highest = number
        }
        return false
    }
}
