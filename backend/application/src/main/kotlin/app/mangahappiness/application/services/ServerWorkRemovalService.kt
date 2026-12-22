package app.mangahappiness.application.services

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.QueueFailure
import app.mangahappiness.application.ports.DownloadedChapterGuard
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.ChapterThumbnailStore
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.application.stores.ServerWorkRemovalStore
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadJob
import java.io.IOException
import java.io.UncheckedIOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Removes a server work: stops its writers, deletes the files of its jobs (their unfinished files and
 * the output a completed job promoted) and its cover, then deletes the work with its jobs, progress
 * and downloaded chapters, whose outputs are recorded for removal in that transaction.
 *
 * The files of each job are deleted while holding that job's [DownloadedChapterGuard] (a completed
 * job's downloaded chapter has its id): a rewrite of the output swaps before and its result is
 * deleted, or finds the output gone and discards its result. Outputs of downloaded chapters without
 * a job are deleted later by the recorded removals, which hold the guard too.
 */
class ServerWorkRemovalService(
    private val library: LibraryRepository,
    private val removal: ServerWorkRemovalStore,
    private val downloads: DownloadCoordinator,
    private val processing: ProcessingCoordinator,
    private val covers: LibraryCoverStore,
    private val clearStaging: (DownloadJob) -> Unit,
    private val guard: DownloadedChapterGuard,
    /** Chapter thumbnails, whose rows leave with the work and whose files are swept after it. */
    private val thumbnails: ChapterThumbnailStore? = null,
) {
    private val lock = ReentrantLock()

    fun remove(identity: MangaIdentity) {
        library.entry(identity)?.libraryId?.let(::remove)
    }

    fun remove(libraryId: String) {
        lock.withLock {
            val jobs = removal.begin(libraryId) ?: return
            val ids = jobs.mapTo(mutableSetOf(), DownloadJob::id)
            downloads.stopWriters(ids)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (true) {
                val processingStopped = processing.stopWriters(ids)
                if (processingStopped && !downloads.hasWriters(ids)) break
                if (System.nanoTime() >= deadline) throw QueueFailure("LIBRARY_REMOVAL_PENDING")
                Thread.sleep(25)
            }
            try {
                // The downloaded chapters go with the work; their outputs are recorded for removal then.
                for (job in jobs) guard.locked(job.id) { clearStaging(job) }
                covers.remove(libraryId)
            } catch (_: FileFailure) {
                throw QueueFailure("LIBRARY_REMOVAL_FILES_FAILED")
            } catch (_: IOException) {
                throw QueueFailure("LIBRARY_REMOVAL_FILES_FAILED")
            } catch (_: UncheckedIOException) {
                throw QueueFailure("LIBRARY_REMOVAL_FILES_FAILED")
            }
            removal.finish(libraryId, ids)
            // The cascade took the work's thumbnail rows; their files go now, outside the transaction.
            runCatching { thumbnails?.sweep() }
        }
    }
}
