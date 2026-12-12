package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.library.ChapterVariants
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.progress.ChapterIdentity

/**
 * Variants of one chapter number: current chapters of a library work with the same
 * canonical number are shown, read and navigated as one chapter, while each keeps its own key,
 * downloads and progress.
 */
object ChapterVariantBusinessService {
    /**
     * The variant groups of [chapters] (the work's current chapters, in list order), ordered by
     * their first variant. The shown variant is the one with the most recent download
     * ([downloadedAt], null without one); without downloads, the latest variant: the greatest name in
     * natural order (`224v2` after `224`, `v10` after `v9`), ties by ID, among the variants the source
     * still lists ([available]) when there are any.
     */
    fun groups(
        chapters: List<Chapter>,
        available: (Chapter) -> Boolean = { true },
        downloadedAt: (Chapter) -> Long? = { null },
    ): List<ChapterVariants> {
        val byNumber = linkedMapOf<Any, MutableList<Chapter>>()
        for (chapter in chapters) {
            val number = ChapterNumber.of(chapter)?.value?.stripTrailingZeros() ?: chapter.reference.id
            byNumber.getOrPut(number) { mutableListOf() } += chapter
        }
        return byNumber.values.map { variants ->
            val listed = variants.filter(available).ifEmpty { variants }
            val latest = listed.maxWith(LATEST)
            val downloaded = variants.mapNotNull { chapter -> downloadedAt(chapter)?.let { chapter to it } }
            val shown = downloaded.maxByOrNull { it.second }?.first ?: latest
            ChapterVariants(shown, latest, variants)
        }
    }

    /**
     * The variant groups of a library work's current chapters, shown by the most recent downloaded
     * chapter of each one's chapter key in [downloads] (the work's downloaded chapters).
     */
    fun groups(
        entry: LibraryEntry,
        downloads: List<DownloadedChapter>,
    ): List<ChapterVariants> {
        val keys = ChapterKeyBusinessService.keys(entry.chapters)
        return groups(
            entry.snapshot.details.chapters,
            available = { entry.chapter(it.reference.id)?.availableAtSource != false },
            downloadedAt = { chapter ->
                DownloadedChapterBusinessService
                    .of(downloads, keys, ChapterIdentity(chapter.reference.sourceId, chapter.mangaId, chapter.reference.id))
                    ?.createdAt
            },
        )
    }

    /** The other variants of [chapterId] in [groups]; empty when it has none or is not listed. */
    fun otherVariants(
        groups: List<ChapterVariants>,
        chapterId: String,
    ): List<Chapter> =
        groups
            .firstOrNull { it.contains(chapterId) }
            ?.variants
            .orEmpty()
            .filter { it.reference.id != chapterId }

    /**
     * [chapters] with one chapter per variant group: the shown variant, or [reading] when it is a
     * variant of that group, so the chapter being read keeps its place among its neighbours.
     */
    fun collapsed(
        groups: List<ChapterVariants>,
        reading: String? = null,
    ): List<Chapter> =
        groups.map { group ->
            reading?.let { id -> group.variants.firstOrNull { it.reference.id == id } } ?: group.shown
        }

    /** Ascending: the latest variant is the greatest name in natural order, then ID. */
    private val LATEST: Comparator<Chapter> =
        Comparator<Chapter> { a, b -> ChapterImportBusinessService.naturalOrder.compare(a.name, b.name) }
            .thenBy { it.reference.id }
}
