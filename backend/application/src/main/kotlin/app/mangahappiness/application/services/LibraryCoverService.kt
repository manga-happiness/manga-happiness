package app.mangahappiness.application.services

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.CoverContent
import app.mangahappiness.application.models.StoredCover
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.domain.models.library.LibraryEntry
import java.io.ByteArrayInputStream

/**
 * Keeps one local copy of each library cover. Covers are still obtained only through the runner; once
 * stored they are served without it, including for entries detached from their source.
 */
class LibraryCoverService(
    private val runtime: SourceRuntime,
    private val library: LibraryRepository,
    private val store: LibraryCoverStore,
) {
    fun stored(libraryId: String): StoredCover? = store.cover(libraryId)

    fun stored(): Map<String, StoredCover> = store.covers()

    fun stored(libraryIds: Collection<String>): Map<String, StoredCover> = store.covers(libraryIds)

    /** Obtains and stores the entry's cover; a failure keeps any previous copy and is reported. */
    fun refresh(libraryId: String): StoredCover {
        val entry = entry(libraryId)
        if (entry.binding == null) throw SourceFailure("LIBRARY_SOURCE_UNKNOWN")
        val (cover, _) = capture(entry)
        return cover ?: throw SourceFailure("STALE_LIBRARY_BINDING")
    }

    /** Best-effort capture after the entry changed; the change itself never fails because of its cover. */
    fun captureQuietly(libraryId: String) {
        runCatching {
            val entry = library.entryById(libraryId) ?: return
            if (entry.binding != null) capture(entry, automatic = true)
        }
    }

    /** Stores [bytes], a cover a person chose, which stays until a person changes it; the entry needs no source. */
    fun upload(
        libraryId: String,
        contentType: String,
        bytes: ByteArray,
    ): StoredCover {
        val entry = entry(libraryId)
        return store.save(libraryId, entry.bindingRevision, contentType, bytes, entry.snapshot.details.manga.coverUrl, chosen = true)
            ?: throw SourceFailure("STALE_LIBRARY_BINDING")
    }

    /** Captures only when the entry's cover address differs from the stored copy's, never over a cover a person chose. */
    fun captureIfChanged(libraryId: String) {
        runCatching {
            val entry = library.entryById(libraryId) ?: return
            val current = store.cover(libraryId) ?: return
            if (current.chosen) return
            if (entry.binding != null && entry.snapshot.details.manga.coverUrl != current.sourceCoverUrl) {
                capture(entry, automatic = true)
            }
        }
    }

    /** The stored copy, or the cover obtained (and stored) now when the entry is bound and has none. */
    fun serve(libraryId: String): CoverContent {
        val entry = entry(libraryId)
        store.cover(libraryId)?.let { return local(it) }
        if (entry.binding == null) throw SourceFailure("COVER_NOT_FOUND")
        val (stored, image) = capture(entry)
        val (type, bytes) = image
        return CoverContent(type, bytes.size.toLong(), stored?.sha256) { ByteArrayInputStream(bytes) }
    }

    /** Forgets the cover of a removed entry and deletes unreferenced files. */
    fun remove(libraryId: String) {
        runCatching { store.remove(libraryId) }
    }

    /** Opened lazily so a revalidated (304) request never reads the file. */
    private fun local(stored: StoredCover): CoverContent =
        CoverContent(stored.contentType, stored.bytes, stored.sha256) {
            store.open(stored) ?: throw SourceFailure("COVER_NOT_FOUND")
        }

    private fun capture(
        entry: LibraryEntry,
        automatic: Boolean = false,
    ): Pair<StoredCover?, Pair<String, ByteArray>> {
        val manga = entry.snapshot.details.manga
        if (manga.coverUrl.isNullOrBlank()) throw SourceFailure("COVER_NOT_FOUND")
        val image = CoverImages.read(runtime.cover(manga.reference))
        val stored =
            store.save(entry.libraryId, entry.bindingRevision, image.first, image.second, manga.coverUrl, automatic = automatic)
        return stored to image
    }

    private fun entry(libraryId: String): LibraryEntry = library.entryById(libraryId) ?: throw SourceFailure("LIBRARY_NOT_FOUND")
}
