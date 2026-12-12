package app.mangahappiness.application.ports

import app.mangahappiness.application.models.ChapterOperationResult
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun

/**
 * What a chapter maintenance run of one kind does to one downloaded chapter, on the maintenance
 * worker's thread. An operation holds no run state: the run, its counts and the chapter in progress
 * belong to the `ChapterMaintenanceService` that calls it.
 *
 * Invariants:
 * - The output changes only through [ChapterOutputRewrite]: a failure, a deletion or replacement of
 *   the chapter meanwhile, or a cancellation leaves the original served and intact.
 * - [apply] returns [ChapterOperationResult.Unchanged] when the output already matches the run's task
 *   and [ChapterOperationResult.Changed] once the new output is served; it records the new size of
 *   the downloaded chapter itself.
 * - It reports [progress] after every file it handles, checks [cancelled] between files and passes it
 *   to any long work, and fails by throwing (`FileFailure`, `ImageEngineFailure`, I/O exceptions);
 *   an interruption by [cancelled] may surface as any of those.
 * - It writes no log: the service writes one line per changed or failed chapter, starting with
 *   [label], unless the operation words the line itself ([ChapterOperationResult.Changed.line],
 *   [failureLine]).
 */
interface ChapterMaintenanceOperation {
    /** How the log lines of this operation start, such as `Image conversion`. */
    val label: String

    fun apply(
        run: ChapterMaintenanceRun,
        chapter: DownloadedChapter,
        progress: (done: Int, total: Int) -> Unit,
        cancelled: () -> Boolean,
    ): ChapterOperationResult

    /**
     * The whole `WARN` line of downloaded chapter [downloadId] ([chapter], when it still exists) that
     * failed with [code] in [run], or null for the service's line built from [label]. Never paths.
     */
    fun failureLine(
        run: ChapterMaintenanceRun,
        downloadId: String,
        chapter: DownloadedChapter?,
        code: String,
    ): String? = null
}
