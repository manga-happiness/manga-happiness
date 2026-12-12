package app.mangahappiness.domain.models.library

import app.mangahappiness.domain.models.catalog.Chapter

/**
 * The current chapters of a work that share one canonical number (variants such as "224" and
 * "224v2"), shown as one chapter. [shown] is the variant read and downloaded from the row; [latest]
 * the variant "Baixar versão mais atual" downloads; [variants] every variant in list order. A
 * chapter without a number, or alone with its number, is a group of one.
 */
data class ChapterVariants(
    val shown: Chapter,
    val latest: Chapter,
    val variants: List<Chapter>,
) {
    /** The variants other than the one shown. */
    val others: List<Chapter> get() = variants.filter { it.reference.id != shown.reference.id }

    fun contains(chapterId: String): Boolean = variants.any { it.reference.id == chapterId }
}
