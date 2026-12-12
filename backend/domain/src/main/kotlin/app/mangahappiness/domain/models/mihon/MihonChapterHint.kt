package app.mangahappiness.domain.models.mihon

import app.mangahappiness.domain.models.catalog.ChapterNumber

/**
 * What the import knows about one chapter of a Mihon backup work: the local chapter ID the source
 * converted, when it did, and the canonical number (from the source, the backup number or the name).
 */
data class MihonChapterHint(
    val chapterId: String?,
    val number: ChapterNumber?,
)
