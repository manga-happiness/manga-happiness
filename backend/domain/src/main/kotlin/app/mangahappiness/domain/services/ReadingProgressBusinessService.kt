package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.LibraryReading
import app.mangahappiness.domain.models.progress.NextReading
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.ReadingState
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId

/**
 * Reading progress rules over a work's chapter list. The decision always uses the reader's
 * canonical order, never the order or page in which the list is displayed.
 */
object ReadingProgressBusinessService {
    fun identity(chapter: Chapter) = ChapterIdentity(chapter.reference.sourceId, chapter.mangaId, chapter.reference.id)

    fun newer(
        existing: Long?,
        candidate: Long?,
    ): Boolean = candidate != null && (existing == null || candidate > existing)

    fun atMidnight(
        date: LocalDate?,
        zone: ZoneId,
    ): Long? = date?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()

    /**
     * Without progress, the first readable chapter starts the work. With progress, the most recently
     * updated readable partial chapter continues at its position, else the first readable chapter
     * not read. Every chapter read is up to date; nothing pending readable is unavailable.
     */
    fun next(
        chapters: List<Chapter>,
        progress: Map<ChapterIdentity, ChapterProgress>,
        readable: (Chapter) -> Boolean,
    ): NextReading {
        val ordered = ReaderChapterOrderBusinessService.ordered(chapters)
        if (ordered.isEmpty()) return NextReading.Unavailable
        val of = { chapter: Chapter -> progress[identity(chapter)] }
        if (ordered.all { of(it)?.read == true }) return NextReading.UpToDate
        val started = ordered.any { of(it)?.state in STARTED }
        if (!started) return ordered.firstOrNull(readable)?.let(NextReading::Start) ?: NextReading.Unavailable
        val partial =
            ordered
                .filter { of(it)?.state == ReadingState.READING && readable(it) }
                .maxByOrNull { checkNotNull(of(it)).updatedAt }
        if (partial != null) return NextReading.Continue(partial, checkNotNull(of(partial)).position)
        return ordered.firstOrNull { of(it)?.read != true && readable(it) }?.let { NextReading.Continue(it, null) }
            ?: NextReading.Unavailable
    }

    /** The [next] action with the number of listed chapters not read, readable or not. */
    fun summary(
        chapters: List<Chapter>,
        progress: Map<ChapterIdentity, ChapterProgress>,
        readable: (Chapter) -> Boolean,
    ): LibraryReading {
        val unread = chapters.count { progress[identity(it)]?.read != true }
        return LibraryReading(next(chapters, progress, readable), unread)
    }

    /**
     * The state and position after [change], or null when [current] already says the same. A
     * position starts reading at the second source page. A read chapter stays read, and an unread
     * mark on a chapter never opened has nothing to record.
     */
    fun applied(
        current: ChapterProgress?,
        change: ProgressChange,
    ): Pair<ReadingState, ReadingPosition?>? {
        val next =
            when (change) {
                is ProgressChange.Position -> {
                    if (current?.read == true) return null
                    if (change.position.sourcePage == 0 && current?.state != ReadingState.READING) return null
                    ReadingState.READING to change.position
                }

                ProgressChange.Complete -> {
                    ReadingState.READ to null
                }

                is ProgressChange.Mark -> {
                    when {
                        change.read -> ReadingState.READ to null
                        current == null -> return null
                        else -> ReadingState.UNREAD to null
                    }
                }
            }
        return next.takeUnless { current != null && current.state == it.first && current.position == it.second }
    }

    /**
     * The progress the user has in the version [identity] of a library chapter: the read
     * or unread state belongs to the chapter key, so the latest mark on any version of it applies;
     * a partial position applies only to the version it was saved in ([own]). [others] is the
     * progress saved in the other versions of the key. The revision is [own]'s, or the mark's when
     * this version has no progress of its own yet.
     */
    fun effective(
        identity: ChapterIdentity,
        own: ChapterProgress?,
        others: List<ChapterProgress>,
    ): ChapterProgress? {
        val mark = (listOfNotNull(own) + others).filter { it.state != ReadingState.READING }.maxByOrNull { it.updatedAt }
        if (own != null && (mark == null || own.updatedAt >= mark.updatedAt)) return own
        mark ?: return null
        return ChapterProgress(identity, mark.state, null, own?.revision ?: mark.revision, mark.updatedAt)
    }

    /**
     * Chapters of the previous edition whose read state may move to the new one after a migration:
     * only when both lists number every chapter and a number appears exactly once on each side.
     * Anything else is ambiguous and keeps only the old history.
     */
    fun equivalents(
        previous: List<Chapter>,
        next: List<Chapter>,
    ): Map<ChapterIdentity, ChapterIdentity> {
        val before = unique(previous) ?: return emptyMap()
        val after = unique(next) ?: return emptyMap()
        return before.entries
            .mapNotNull { (number, chapter) -> after[number]?.let { identity(chapter) to identity(it) } }
            .filter { (from, to) -> from != to }
            .toMap()
    }

    /** The canonical chapter number, when the chapter has one. */
    fun number(chapter: Chapter): BigDecimal? = ChapterNumber.of(chapter)?.value

    private fun unique(chapters: List<Chapter>): Map<BigDecimal, Chapter>? {
        val numbers = chapters.map { number(it) ?: return null }
        val counts = numbers.groupingBy { it }.eachCount()
        return chapters.indices.filter { counts[numbers[it]] == 1 }.associate { numbers[it] to chapters[it] }
    }

    private val STARTED = setOf(ReadingState.READING, ReadingState.READ)
}
