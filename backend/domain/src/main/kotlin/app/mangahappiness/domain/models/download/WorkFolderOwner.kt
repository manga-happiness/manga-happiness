package app.mangahappiness.domain.models.download

import app.mangahappiness.domain.models.catalog.MangaIdentity

/** The work a download folder belongs to: a library work, or a source work outside the library. */
sealed interface WorkFolderOwner {
    data class Library(
        val libraryId: String,
    ) : WorkFolderOwner

    data class Source(
        val work: MangaIdentity,
    ) : WorkFolderOwner
}
