package app.mangahappiness.application.stores

import app.mangahappiness.application.models.StoredChapterThumbnail
import java.io.InputStream

/**
 * Local copies of library chapter thumbnails: metadata in business storage, keyed by library and chapter
 * ID, and files in the data volume addressed by content, one per distinct image.
 */
interface ChapterThumbnailStore {
    /** The stored thumbnail of a chapter, or null when there is none or its file is missing. */
    fun thumbnail(
        libraryId: String,
        chapterId: String,
    ): StoredChapterThumbnail?

    /** The thumbnails recorded for the chapters of [libraryId], by chapter ID, from business storage only. */
    fun recorded(libraryId: String): Map<String, StoredChapterThumbnail>

    /** Streams a stored thumbnail; null when its file disappeared. */
    fun open(thumbnail: StoredChapterThumbnail): InputStream?

    /**
     * Writes the file and then replaces the chapter's thumbnail. Returns null without changing anything
     * when the entry no longer exists, its binding revision changed, or its chapter no longer lists
     * [sourceThumbnailUrl] as its thumbnail.
     */
    fun save(
        libraryId: String,
        chapterId: String,
        expectedBindingRevision: Long,
        sourceThumbnailUrl: String,
        contentType: String,
        bytes: ByteArray,
    ): StoredChapterThumbnail?

    /** Deletes files no thumbnail references and abandoned temporary files; outside any business transaction. */
    fun sweep()

    /** Bytes taken by the distinct stored thumbnail files. */
    fun usageBytes(): Long

    /**
     * Forgets every stored thumbnail and deletes their files; entries, chapter lists and covers are
     * untouched, and thumbnails are obtained again when shown. Returns the bytes freed.
     */
    fun removeAll(): Long
}
