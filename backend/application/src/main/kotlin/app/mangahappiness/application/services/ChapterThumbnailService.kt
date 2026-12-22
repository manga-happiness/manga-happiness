package app.mangahappiness.application.services

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.CoverContent
import app.mangahappiness.application.models.StoredChapterThumbnail
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.ChapterThumbnailStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.library.LibraryEntry
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

/**
 * Chapter thumbnails of a work's chapter list. A library chapter's thumbnail is obtained through the runner
 * only when its row is shown and no copy is stored for its current address, then stored and served without
 * the runner (detached works included); a local chapter, or a work without a source, is served only from its
 * stored copy. A catalog chapter's thumbnail always comes from the source and is never stored. Captures of one
 * chapter never overlap, and a failed capture is remembered for a while (bounded) so showing the row again
 * does not ask the runner again.
 */
class ChapterThumbnailService(
    private val runtime: SourceRuntime,
    private val library: LibraryRepository,
    private val store: ChapterThumbnailStore,
    /** The catalog kept in memory for works outside the library. */
    private val catalog: (sourceId: String, mangaId: String) -> CatalogSnapshot?,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val captures = ConcurrentHashMap<String, Any>()
    private val failures = FailureMemory(MAX_FAILURES, FAILURE_TTL_MILLIS)

    /** The thumbnail of a library chapter: its stored copy, or one obtained (and stored) now when it may be. */
    fun library(
        libraryId: String,
        chapterId: String,
    ): CoverContent {
        val entry = library.entryById(libraryId) ?: throw SourceFailure("LIBRARY_NOT_FOUND")
        val chapter = entry.chapter(chapterId) ?: throw notFound()
        current(entry, chapter)?.let { return local(it) }
        val url = chapter.chapter.thumbnailUrl
        if (entry.binding == null || chapter.local || url == null) throw notFound()
        val key = "$libraryId\u0000$chapterId"
        val lock = captures.computeIfAbsent(key) { Any() }
        try {
            synchronized(lock) {
                // Another request may have stored it while this one waited.
                store.thumbnail(libraryId, chapterId)?.takeIf { it.sourceThumbnailUrl == url }?.let { return local(it) }
                val failure = "$key\u0000$url"
                if (failures.contains(failure, now())) throw notFound()
                val image =
                    try {
                        CoverImages.read(runtime.chapterThumbnail(chapter.chapter))
                    } catch (error: SourceFailure) {
                        failures.add(failure, now())
                        throw notFound().apply { initCause(error) }
                    }
                val (type, bytes) = image
                val stored = store.save(libraryId, chapterId, entry.bindingRevision, url, type, bytes)
                return CoverContent(type, bytes.size.toLong(), stored?.sha256) { ByteArrayInputStream(bytes) }
            }
        } finally {
            captures.remove(key, lock)
        }
    }

    /** The thumbnail of a catalog chapter, from the source; nothing is stored. */
    fun catalog(
        sourceId: String,
        mangaId: String,
        chapterId: String,
    ): CoverContent {
        val chapter =
            catalog(sourceId, mangaId)?.details?.chapters?.firstOrNull { it.reference.id == chapterId } ?: throw notFound()
        if (chapter.thumbnailUrl == null) throw notFound()
        val (type, bytes) = CoverImages.read(runtime.chapterThumbnail(chapter))
        return CoverContent(type, bytes.size.toLong(), null) { ByteArrayInputStream(bytes) }
    }

    /**
     * The relative link of each chapter's thumbnail in [entry]'s list, by chapter ID: versioned by content when a
     * copy is stored for its current address, unversioned when only the source declares one (and it may still be
     * obtained), absent otherwise.
     */
    fun libraryLinks(entry: LibraryEntry): Map<String, String> {
        val stored = store.recorded(entry.libraryId)
        return entry.chapters
            .mapNotNull { chapter ->
                val base = "api/library/entries/${segment(entry.libraryId)}/chapters/${segment(chapter.id)}/thumbnail"
                val copy = stored[chapter.id]?.takeIf { usable(it, chapter) }
                when {
                    copy != null -> chapter.id to "$base?v=${copy.sha256}"
                    chapter.chapter.thumbnailUrl != null && entry.binding != null && !chapter.local -> chapter.id to base
                    else -> null
                }
            }.toMap()
    }

    /** The relative link of a catalog chapter's thumbnail, when its source declares one. */
    fun catalogLink(
        sourceId: String,
        mangaId: String,
        chapterId: String,
        thumbnailUrl: String?,
    ): String? = thumbnailUrl?.let { "api/catalog/${segment(sourceId)}/${segment(mangaId)}/chapters/${segment(chapterId)}/thumbnail" }

    private fun current(
        entry: LibraryEntry,
        chapter: LibraryChapter,
    ): StoredChapterThumbnail? = store.thumbnail(entry.libraryId, chapter.id)?.takeIf { usable(it, chapter) }

    /** A copy serves while its chapter keeps the address it came from; a local chapter keeps the copy it has. */
    private fun usable(
        stored: StoredChapterThumbnail,
        chapter: LibraryChapter,
    ): Boolean = stored.sourceThumbnailUrl == chapter.chapter.thumbnailUrl || (chapter.local && chapter.chapter.thumbnailUrl == null)

    /** Opened lazily so a revalidated (304) request never reads the file. */
    private fun local(stored: StoredChapterThumbnail): CoverContent =
        CoverContent(stored.contentType, stored.bytes, stored.sha256) {
            store.open(stored) ?: throw notFound()
        }

    private fun notFound() = SourceFailure("THUMBNAIL_NOT_FOUND")

    private fun segment(text: String) = URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20")

    /** Failed captures by chapter and address, at most [capacity] and each for [ttlMillis]. */
    private class FailureMemory(
        private val capacity: Int,
        private val ttlMillis: Long,
    ) {
        private val entries = LinkedHashMap<String, Long>()

        @Synchronized
        fun add(
            key: String,
            at: Long,
        ) {
            entries.remove(key)
            entries[key] = at + ttlMillis
            while (entries.size > capacity) entries.remove(entries.keys.first())
        }

        @Synchronized
        fun contains(
            key: String,
            at: Long,
        ): Boolean {
            val until = entries[key] ?: return false
            if (until > at) return true
            entries.remove(key)
            return false
        }
    }

    companion object {
        const val MAX_FAILURES = 10_000
        const val FAILURE_TTL_MILLIS = 10 * 60 * 1000L
    }
}
