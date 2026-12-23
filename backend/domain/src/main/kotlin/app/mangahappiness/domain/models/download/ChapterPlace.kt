package app.mangahappiness.domain.models.download

import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.progress.ChapterIdentity

/**
 * What at most one downloaded chapter may occupy: a chapter number of a work, whatever the source,
 * version or translation group; for a chapter without a number, its key in its work or, without a
 * key, its source identity.
 */
sealed interface ChapterPlace {
    /** The canonical [number] of the library work [libraryId]. */
    data class LibraryNumber(
        val libraryId: String,
        val number: String,
    ) : ChapterPlace

    /** The canonical [number] of a source work outside the library. */
    data class SourceNumber(
        val work: MangaIdentity,
        val number: String,
    ) : ChapterPlace

    data class Keyed(
        val libraryId: String,
        val key: String,
    ) : ChapterPlace

    data class Identified(
        val identity: ChapterIdentity,
    ) : ChapterPlace
}
