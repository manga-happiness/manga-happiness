package app.mangahappiness.application.models

import app.mangahappiness.domain.models.library.ChapterCheckItem

/**
 * One work of a chapter check as its report shows it: the [item] and, while the work is still in
 * the library, its stored cover, its public address at the source and the source segment of its
 * page ([librarySourceId]).
 */
data class ChapterCheckWork(
    val item: ChapterCheckItem,
    val inLibrary: Boolean = false,
    val coverUrl: String? = null,
    val url: String? = null,
    val librarySourceId: String? = null,
)
