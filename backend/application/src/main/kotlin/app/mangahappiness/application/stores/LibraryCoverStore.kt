package app.mangahappiness.application.stores

import app.mangahappiness.application.models.StoredCover
import java.io.InputStream

/** Local copies of library covers: metadata in business storage, content-addressed files in the data volume. */
interface LibraryCoverStore {
    /** The stored cover of an entry, or null when there is none or its file is missing. */
    fun cover(libraryId: String): StoredCover?

    /** Stored covers by library ID, omitting rows whose file is missing. */
    fun covers(): Map<String, StoredCover>

    fun covers(libraryIds: Collection<String>): Map<String, StoredCover>

    /**
     * The covers recorded for [libraryIds], from business storage only: their files are not looked at,
     * so a search can link them without touching the disk (a missing file answers when it is fetched).
     */
    fun recorded(libraryIds: Collection<String>): Map<String, StoredCover>

    /** Streams a stored cover; null when its file disappeared. */
    fun open(cover: StoredCover): InputStream?

    /**
     * Atomically writes the file and then replaces the entry's cover, [chosen] by a person or
     * obtained from the source. Returns null without changing anything when the entry no longer
     * exists, its binding revision changed or an [automatic] capture would replace a chosen cover.
     */
    fun save(
        libraryId: String,
        expectedBindingRevision: Long,
        contentType: String,
        bytes: ByteArray,
        sourceCoverUrl: String?,
        chosen: Boolean = false,
        automatic: Boolean = false,
    ): StoredCover?

    /** Forgets the entry's cover and deletes files that are no longer referenced. */
    fun remove(libraryId: String)

    /** Deletes unreferenced files and abandoned temporary files. */
    fun sweep()

    /** Bytes taken by the stored cover files. */
    fun usageBytes(): Long

    /**
     * Forgets every stored cover and deletes their files; library entries are untouched and covers are
     * captured again when requested. Returns the bytes freed.
     */
    fun removeAll(): Long
}
