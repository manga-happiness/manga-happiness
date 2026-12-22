package app.mangahappiness.application.services

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.StorageFailure
import app.mangahappiness.application.models.StorageCleanup
import app.mangahappiness.application.models.StorageUsage
import app.mangahappiness.application.ports.DownloadedChapterGuard
import app.mangahappiness.application.stores.ChapterOutputStore
import app.mangahappiness.application.stores.ChapterThumbnailStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.domain.models.download.DownloadedChapter
import java.io.IOException
import java.io.UncheckedIOException
import java.util.concurrent.locks.ReentrantLock

/**
 * Measures and frees the space taken by stored covers, chapter thumbnails and downloaded chapters. Deletions are
 * serialized; a concurrent request is rejected instead of waiting. Library entries and the download
 * history are kept: covers come back when requested, and a job whose downloaded chapter was deleted
 * stays in the history without files.
 *
 * Each downloaded chapter loses its files and then its record while this service holds the
 * chapter's [DownloadedChapterGuard], re-reading the record under it: a rewrite of that output (an
 * image or container conversion) either swaps before and its result is deleted with the chapter,
 * at the path the record names by then, or finds the chapter gone and discards its result. No
 * converted output is ever left on disk without its record.
 */
class StorageService(
    private val covers: LibraryCoverStore,
    private val outputs: ChapterOutputStore,
    private val downloads: DownloadedChapterStore,
    private val guard: DownloadedChapterGuard,
    private val thumbnails: ChapterThumbnailStore? = null,
) {
    private val lock = ReentrantLock()

    fun usage(): StorageUsage = available { StorageUsage(covers.usageBytes(), outputs.usageBytes(), thumbnails?.usageBytes() ?: 0) }

    fun deleteCovers(): StorageCleanup = exclusive { StorageCleanup(available(covers::removeAll), 0, 0) }

    /** Deletes every stored chapter thumbnail; covers, chapter lists and downloads are untouched. */
    fun deleteThumbnails(): StorageCleanup = exclusive { StorageCleanup(available { thumbnails?.removeAll() ?: 0 }, 0, 0) }

    /**
     * Deletes every downloaded chapter registered when the call starts: each output is deleted before
     * its record, so an interruption leaves at worst a record without files, which the next run
     * removes. Throws [StorageFailure] `STORAGE_PARTIAL_CLEANUP` with the counts when some were kept.
     */
    fun deleteChapters(): StorageCleanup =
        exclusive {
            var freed = 0L
            var removed = 0
            var failed = 0
            for (listed in downloads.all()) {
                guard.locked(listed.id) {
                    // Re-read under the guard: a container conversion may have moved the output meanwhile.
                    val chapter = downloads.downloaded(listed.id) ?: return@locked
                    val bytes =
                        try {
                            outputs.removeOutput(chapter.relativePath, chapter.id)
                        } catch (failure: Exception) {
                            if (!failure.isDiskFailure()) throw failure
                            failed++
                            return@locked
                        }
                    freed += bytes
                    // A record that changed meanwhile (replaced by a new download) keeps its new files.
                    if (downloads.delete(chapter.id, chapter.relativePath)) removed++
                }
            }
            val cleanup = StorageCleanup(freed, removed, failed)
            if (failed > 0) throw StorageFailure("STORAGE_PARTIAL_CLEANUP", cleanup)
            cleanup
        }

    /**
     * Deletes the files of downloaded chapter [downloadId], then its record. Throws [StorageFailure]
     * `CHAPTER_OUTPUT_NOT_FOUND` when it is unknown and `CHAPTER_OUTPUT_CHANGED` when its record
     * changed while its files were deleted.
     */
    fun deleteChapter(downloadId: String): StorageCleanup =
        exclusive {
            guard.locked(downloadId) {
                val chapter = downloads.downloaded(downloadId) ?: throw StorageFailure("CHAPTER_OUTPUT_NOT_FOUND")
                val freed = available { outputs.removeOutput(chapter.relativePath, chapter.id) }
                if (!downloads.delete(chapter.id, chapter.relativePath)) throw StorageFailure("CHAPTER_OUTPUT_CHANGED")
                StorageCleanup(freed, 1, 0)
            }
        }

    /**
     * Deletes the files of [chapter], then its record, outside the storage lock but holding the
     * chapter's guard: the automatic removal uses it. The record is re-read under the guard, so an
     * output a container conversion moved meanwhile is deleted where it is now. Returns whether the
     * record was deleted; disk failures propagate and keep the record.
     */
    fun deleteDownloaded(chapter: DownloadedChapter): Boolean =
        guard.locked(chapter.id) {
            val current = downloads.downloaded(chapter.id) ?: return@locked false
            outputs.removeOutput(current.relativePath, current.id)
            downloads.delete(current.id, current.relativePath)
        }

    private fun <T> available(action: () -> T): T =
        try {
            action()
        } catch (failure: Exception) {
            if (!failure.isDiskFailure()) throw failure
            throw StorageFailure("STORAGE_UNAVAILABLE").apply { initCause(failure) }
        }

    private fun Exception.isDiskFailure(): Boolean = this is FileFailure || this is IOException || this is UncheckedIOException

    private fun <T> exclusive(action: () -> T): T {
        if (!lock.tryLock()) throw StorageFailure("STORAGE_OPERATION_IN_PROGRESS")
        try {
            return action()
        } finally {
            lock.unlock()
        }
    }
}
