package app.mangahappiness.application.services

import app.mangahappiness.application.models.ChapterOperationResult
import app.mangahappiness.application.ports.ChapterMaintenanceOperation
import app.mangahappiness.application.ports.ChapterOutputRewrite
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask

/**
 * The container conversion of one downloaded chapter, for runs of kind `CONTAINER`: moves its output
 * to the run's target container (a folder of images or a CBZ) through
 * [ChapterOutputRewrite.convertContainer], keeping every image byte.
 *
 * Invariants:
 * - A chapter whose record is already in the target container answers
 *   [ChapterOperationResult.Unchanged] without reading or touching any file.
 * - The chapter switches only by the conditional update of its record
 *   ([DownloadedChapterStore.relocated], with the path and format it was read with), which also records
 *   the new size; a refused update leaves the original served and fails as changed.
 * - An old output that could not be deleted yet still counts as converted: it is never served again
 *   and the rewriter's recovery deletes it later.
 * - Progress advances after every image written into the new container.
 */
class ContainerOperation(
    private val downloads: DownloadedChapterStore,
    private val rewriter: ChapterOutputRewrite,
) : ChapterMaintenanceOperation {
    override val label: String = "Container conversion"

    override fun apply(
        run: ChapterMaintenanceRun,
        chapter: DownloadedChapter,
        progress: (done: Int, total: Int) -> Unit,
        cancelled: () -> Boolean,
    ): ChapterOperationResult {
        val task = run.task as? ChapterMaintenanceTask.Container ?: error("Run ${run.id} is not a container conversion")
        val target = task.target
        if (chapter.format == target) return ChapterOperationResult.Unchanged
        val result =
            rewriter.convertContainer(chapter, target, progress, cancelled) { path, bytes ->
                downloads.relocated(chapter.id, chapter.relativePath, path, target, bytes)
            }
        return ChapterOperationResult.Changed(
            result.previousBytes,
            result.bytes,
            result.files,
            "converted from ${chapter.format.name} to ${target.name}, ${result.files} files",
        )
    }
}
