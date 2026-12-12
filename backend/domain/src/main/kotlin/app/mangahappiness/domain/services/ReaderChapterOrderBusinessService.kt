package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.ChapterNumber

/**
 * Reading order of a work's chapters. Sources list chapters newest first, so the reading order
 * starts from the reversed source order. The numbered chapters are then reordered among
 * themselves by their canonical number, in the positions numbered chapters occupy; a chapter
 * without a number keeps its position. Equal numbers keep the reading order of the source list.
 */
object ReaderChapterOrderBusinessService {
    fun ordered(chapters: List<Chapter>): List<Chapter> {
        val reading = chapters.asReversed()
        val numbers = reading.map(ChapterNumber::of)
        val numbered = reading.indices.filter { numbers[it] != null }
        val sorted = numbered.sortedWith(compareBy<Int> { numbers[it] }.thenBy { it })
        val result = reading.toMutableList()
        numbered.forEachIndexed { slot, position -> result[position] = reading[sorted[slot]] }
        return result
    }

    /** The chapters before and after [chapterId] in reading order; both null when it is not listed. */
    fun neighbours(
        chapters: List<Chapter>,
        chapterId: String,
    ): Pair<Chapter?, Chapter?> {
        val ordered = ordered(chapters)
        val position = ordered.indexOfFirst { it.reference.id == chapterId }
        if (position < 0) return null to null
        return ordered.getOrNull(position - 1) to ordered.getOrNull(position + 1)
    }
}
