package app.mangahappiness.application.services

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.ports.DownloadedChapterGuard
import app.mangahappiness.application.stores.ChapterOutputStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.OutputRemovalStore
import app.mangahappiness.domain.models.download.OutputRemoval
import java.io.IOException
import java.io.UncheckedIOException

/**
 * Deletes the outputs recorded for removal, outside any transaction: after a replacement, a
 * duplicate left by the migration or a work removal. An output is deleted only under `library/`,
 * without links and when its manifest names the expected downloaded chapter; one whose id has a
 * downloaded chapter again (a restore brought it back) is never deleted. A removal that fails on the
 * disk stays recorded and is retried on the next run.
 *
 * Each removal is checked and deleted while holding the downloaded chapter's
 * [DownloadedChapterGuard], so it waits for a rewrite swapping that output and then deletes what the
 * swap left: a converted output never survives the removal of its chapter.
 */
class OutputRemovalService(
    private val removals: OutputRemovalStore,
    private val downloads: DownloadedChapterStore,
    private val outputs: ChapterOutputStore,
    private val guard: DownloadedChapterGuard,
    private val log: WorkLog = WorkLog.NONE,
) {
    /** One pass over the recorded removals; returns how many were settled. */
    @Synchronized
    fun run(): Int = removals.removals().count { removal -> guard.locked(removal.downloadId) { settle(removal) } }

    /** Deletes the output of [removal] unless its downloaded chapter exists again; true when it was settled. */
    private fun settle(removal: OutputRemoval): Boolean {
        if (downloads.downloaded(removal.downloadId) != null) {
            removals.finish(removal)
            return true
        }
        try {
            outputs.removeOutput(removal.relativePath, removal.downloadId)
        } catch (failure: FileFailure) {
            if (failure.code !in NOT_OURS) return false
            // Not an output of this downloaded chapter: it is kept and the removal forgotten.
            log.within(mapOf("download" to removal.downloadId)) { log.warn("Output kept on removal code=${failure.code}") }
        } catch (_: IOException) {
            return false
        } catch (_: UncheckedIOException) {
            return false
        }
        removals.finish(removal)
        return true
    }

    private companion object {
        val NOT_OURS = setOf("OUTPUT_CONFLICT", "INVALID_STORAGE_PATH", "INVALID_STORAGE_ID", "LINKED_STORAGE_PATH")
    }
}
