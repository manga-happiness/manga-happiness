package app.mangahappiness.application.models

import app.mangahappiness.domain.models.library.LibraryEntry

/** A library work as the reading API shows it, from persisted metadata only; [cover] is its local copy. */
class ReadingWork(
    val entry: LibraryEntry,
    val cover: StoredCover?,
) {
    val libraryId: String get() = entry.libraryId
}
