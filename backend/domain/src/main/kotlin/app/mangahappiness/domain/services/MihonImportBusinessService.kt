package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.library.Category
import app.mangahappiness.domain.models.mihon.MihonChapterHint
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.ReadingState
import java.math.BigDecimal

/** Merge rules of the Mihon import: matching chapters, merging progress and categories without regressing. */
object MihonImportBusinessService {
    /**
     * The backup chapters matched to [target]: by the converted chapter ID when the list has it,
     * otherwise by canonical number when exactly one listed chapter carries it (variants sharing a
     * number are not a reliable equivalence). Keys are indexes of [hints].
     */
    fun matchChapters(
        target: List<Chapter>,
        hints: List<MihonChapterHint>,
    ): Map<Int, Chapter> {
        val byId = target.associateBy { it.reference.id }
        val byNumber = target.groupBy { ChapterNumber.of(it) }.filterKeys { it != null }

        return hints
            .mapIndexedNotNull { index, hint ->
                val chapter =
                    hint.chapterId?.let(byId::get)
                        ?: hint.number?.let { number -> byNumber[number]?.singleOrNull() }

                chapter?.let { index to it }
            }.toMap()
    }

    /** The canonical number of a backup chapter: the source's number, the backup number when known, else the name. */
    fun number(
        sourceNumber: String?,
        backupNumber: Float,
        name: String,
    ): ChapterNumber? =
        ChapterNumber.ofSource(sourceNumber)
            ?: backupNumber.takeIf { it >= 0f && it.isFinite() }?.let { ChapterNumber.ofSource(BigDecimal(it.toString()).toPlainString()) }
            ?: ChapterNumber.recognize(null, name)

    /**
     * The change that brings [current] to the most advanced of both: read wins over reading, which
     * wins over unread; between two readings the larger page wins. [lastPageRead] is the 0-based page
     * of the source; the first page alone is not progress. Null when the server is already as far.
     */
    fun progressChange(
        current: ChapterProgress?,
        read: Boolean,
        lastPageRead: Long,
    ): ProgressChange? {
        if (current?.read == true) return null
        if (read) return ProgressChange.Mark(true)
        val page = lastPageRead.coerceAtMost(MAX_PAGE.toLong()).toInt()

        if (page <= 0) return null
        val position = current?.position

        if (current?.state == ReadingState.READING && position != null && position.sourcePage >= page) return null

        return ProgressChange.Position(ReadingPosition(sourcePage = page, part = 1, imageIndex = page))
    }

    /** The account's category with the same name, ignoring case and surrounding spaces. */
    fun category(
        existing: List<Category>,
        name: String,
    ): Category? = existing.firstOrNull { it.key == Category.key(name) }

    private const val MAX_PAGE = 100_000
}
