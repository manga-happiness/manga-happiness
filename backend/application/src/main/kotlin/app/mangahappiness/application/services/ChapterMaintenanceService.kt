package app.mangahappiness.application.services

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.ChapterMaintenanceProgress
import app.mangahappiness.application.models.ChapterOperationResult
import app.mangahappiness.application.ports.ChapterMaintenanceOperation
import app.mangahappiness.application.ports.ChapterOutputRewrite
import app.mangahappiness.application.ports.DownloadProcessingActivity
import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceItem
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceOutcome
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import java.io.IOException
import java.io.UncheckedIOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Runs the active chapter maintenance run, of any kind: one chapter at a time, in the order fixed
 * when the run started, on the single thread that calls [runActive] (the background worker of the
 * server), applying the [ChapterMaintenanceOperation] registered for the run's kind in [operations].
 *
 * Invariants:
 * - Before each chapter it waits while download processing is busy, so maintenance never delays a
 *   download; a download that starts processing during a chapter shares the machine with this one
 *   chapter at a time.
 * - The output changes only through the operation, which goes through [ChapterOutputRewrite]: a
 *   failure, a deletion or replacement of the chapter meanwhile, or a cancellation leaves the
 *   original served and intact.
 * - Every finished chapter is recorded by a conditional update that also counts it. A chapter
 *   interrupted by a cancellation or a stop is not recorded: it stays pending and, after a restart,
 *   is processed again from its original output.
 * - Cancellation ([cancel], or the run found cancelling) stops the operation through its `cancelled`
 *   callback and ends the run as cancelled with the counts of that moment. A stop of the process
 *   ([runActive]'s `stopping`) leaves the run running, to resume at the next start.
 * - A run whose kind has no operation ends as failed, with one `WARN`, without touching a chapter.
 * - The log gets one `INFO` per changed chapter and one `WARN` per failed one, starting with the
 *   operation's label or worded by the operation (the image conversion's `ChapterConversionLog`),
 *   with ids, titles, counts and sizes only, never paths; nothing per file or per chapter that
 *   already matched the task.
 * - The chapter in progress ([progress]) lives only in memory: set when a chapter starts, advanced
 *   after every file the operation reports and cleared when the chapter ends, whatever its outcome,
 *   and when [runActive] returns. Each change raises [progressChanges].
 */
class ChapterMaintenanceService(
    private val store: ChapterMaintenanceStore,
    private val downloads: DownloadedChapterStore,
    private val operations: Map<ChapterMaintenanceKind, ChapterMaintenanceOperation>,
    private val processing: DownloadProcessingActivity,
    private val log: WorkLog = WorkLog.NONE,
    private val now: () -> Long = System::currentTimeMillis,
    /** How long to wait before looking again while download processing is busy. */
    private val processingPollMillis: Long = 1_000,
) {
    private val lock = ReentrantLock()
    private val signal = lock.newCondition()
    private var signalled = false

    /** The run whose cancellation was requested in this process, seen by the operation between files. */
    private val cancelled = AtomicReference<String?>(null)

    private val current = AtomicReference<ChapterMaintenanceProgress?>(null)
    private val changes = AtomicLong()

    /** The chapter being processed right now, or null; never persisted. */
    fun progress(): ChapterMaintenanceProgress? = current.get()

    /** How many times [progress] changed since this process started. */
    fun progressChanges(): Long = changes.get()

    private fun track(value: ChapterMaintenanceProgress?) {
        if (value == null && current.get() == null) return
        current.set(value)
        changes.incrementAndGet()
    }

    /** Wakes the worker waiting in [await]: a run started, was cancelled, or the process stops. */
    fun wake() {
        lock.withLock {
            signalled = true
            signal.signalAll()
        }
    }

    /** Signals the cancellation of run [runId] (already recorded as cancelling) to the chapter in progress. */
    fun cancel(runId: String) {
        cancelled.set(runId)
        wake()
    }

    /** Waits until [wake] or for [millis], whichever comes first. */
    fun await(millis: Long) {
        lock.withLock {
            if (!signalled) signal.await(millis, TimeUnit.MILLISECONDS)
            signalled = false
        }
    }

    /**
     * Ends a run left cancelling (by a stop while it was cancelling, or a worker that stopped before
     * closing it) as cancelled, with its counts as they are; called at startup and once the worker
     * stopped for a restore. Returns the run it closed.
     */
    fun settleCancelling(): ChapterMaintenanceRun? {
        val run = store.active()?.takeIf { it.state == ChapterMaintenanceState.CANCELLING } ?: return null
        return store.finish(run.id, ChapterMaintenanceState.CANCELLED, now())
    }

    /**
     * Processes the active run, if any, until it completes, is cancelled, fails or [stopping] answers
     * true (then the run stays running and the chapter in progress stays pending). An unexpected
     * error outside a chapter ends the run as failed, unless the process is stopping.
     */
    fun runActive(stopping: () -> Boolean) {
        var run = store.active() ?: return
        try {
            while (true) {
                if (run.state == ChapterMaintenanceState.CANCELLING || cancelled.get() == run.id) {
                    store.finish(run.id, ChapterMaintenanceState.CANCELLED, now())
                    return
                }
                if (stopping()) return
                val operation = operations[run.kind]
                if (operation == null) {
                    log.warn("Chapter maintenance run ${run.id} of kind ${run.kind.name} has no operation; it ended failed")
                    store.finish(run.id, ChapterMaintenanceState.FAILED, now())
                    return
                }
                if (processing.busy()) {
                    await(processingPollMillis)
                    run = store.active() ?: return
                    continue
                }
                val item = store.nextPending(run.id)
                if (item == null) {
                    store.finish(run.id, ChapterMaintenanceState.COMPLETED, now())
                    return
                }
                val current = run
                val finished = process(operation, current, item) { cancelled.get() == current.id || stopping() }
                if (finished != null) store.finishItem(run.id, item.downloadId, finished.outcome, finished.code)
                run = store.active() ?: return
            }
        } catch (failure: Exception) {
            if (stopping()) return
            log.warn("Chapter maintenance run ${run.id} stopped by an unexpected error: ${failure.javaClass.simpleName}")
            runCatching { store.finish(run.id, ChapterMaintenanceState.FAILED, now()) }
        } finally {
            track(null)
        }
    }

    /**
     * Applies [operation] to the chapter of [item]; returns the item with its final outcome, or null
     * when [cancelled] interrupted it (it then stays pending and its output untouched).
     */
    private fun process(
        operation: ChapterMaintenanceOperation,
        run: ChapterMaintenanceRun,
        item: ChapterMaintenanceItem,
        cancelled: () -> Boolean,
    ): ChapterMaintenanceItem? {
        val chapter =
            downloads.downloaded(item.downloadId) ?: return failed(operation, run, item, null, ChapterOutputRewrite.CHAPTER_CHANGED)
        // The record's count stands in for the manifest's until the operation reports its first file.
        var progress =
            ChapterMaintenanceProgress(
                run.id,
                chapter.id,
                chapter.mangaTitle.takeIf(String::isNotBlank),
                chapter.chapterName.takeIf(String::isNotBlank),
                0,
                chapter.fileCount,
            )
        track(progress)
        val result =
            try {
                operation.apply(
                    run,
                    chapter,
                    { done, total ->
                        progress = progress.copy(filesDone = done, filesTotal = total)
                        track(progress)
                    },
                    cancelled,
                )
            } catch (failure: Exception) {
                if (runCatching(cancelled).getOrDefault(false)) return null
                return failed(operation, run, item, chapter, code(failure))
            } finally {
                track(null)
            }
        return when (result) {
            ChapterOperationResult.Unchanged -> {
                item.copy(outcome = ChapterMaintenanceOutcome.ALREADY)
            }

            is ChapterOperationResult.Changed -> {
                log.info(
                    result.line
                        ?: (
                            "${operation.label}: download ${chapter.id} (${describe(chapter)}) ${result.detail}, " +
                                "${result.previousBytes} -> ${result.bytes} bytes"
                        ),
                )
                item.copy(outcome = ChapterMaintenanceOutcome.CONVERTED)
            }
        }
    }

    private fun failed(
        operation: ChapterMaintenanceOperation,
        run: ChapterMaintenanceRun,
        item: ChapterMaintenanceItem,
        chapter: DownloadedChapter?,
        code: String,
    ): ChapterMaintenanceItem {
        val described = chapter?.let { " (${describe(it)})" } ?: ""
        log.warn(
            operation.failureLine(run, item.downloadId, chapter, code)
                ?: "${operation.label}: download ${item.downloadId}$described kept its original output, code $code",
        )
        return item.copy(outcome = ChapterMaintenanceOutcome.FAILED, code = code)
    }

    private fun describe(chapter: DownloadedChapter): String = "work \"${chapter.mangaTitle}\", chapter \"${chapter.chapterName}\""

    private fun code(failure: Exception): String =
        when (failure) {
            is FileFailure -> failure.code
            is ImageEngineFailure -> failure.code
            is IOException, is UncheckedIOException -> STORAGE_UNAVAILABLE
            else -> CONVERSION_FAILED
        }

    companion object {
        /** The output could not be read or written (a full disk, a file in use). */
        const val STORAGE_UNAVAILABLE = "STORAGE_UNAVAILABLE"

        /** Anything else that failed the chapter. */
        const val CONVERSION_FAILED = "CONVERSION_FAILED"
    }
}
