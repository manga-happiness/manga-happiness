package app.mangahappiness.application.services

import app.mangahappiness.application.models.ChapterConversionOrigin
import app.mangahappiness.application.models.ChapterConversionTally
import app.mangahappiness.application.models.ChapterOperationResult
import app.mangahappiness.application.models.ImageWriteResult
import app.mangahappiness.application.models.OutputRewriteDecision
import app.mangahappiness.application.ports.ChapterMaintenanceOperation
import app.mangahappiness.application.ports.ChapterOutputRewrite
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask

/**
 * The image format conversion of one downloaded chapter, for runs of kind `IMAGE_FORMAT`: rewrites
 * its output through [ChapterOutputRewrite], writing each image through [ImageEncodingWriter] (the
 * routine downloads and imports share), and records the new size of the downloaded chapter.
 *
 * Invariants:
 * - Each image is identified by its header, never by its name, and written in the encoding
 *   `ImageEncodingBusinessService.writeAs` decides for the run's target and filter: animated images,
 *   images already in the target format, images whose format is outside the run's filter and images
 *   too large for any target stay as they are, and an image too large for WebP is written as JPEG at
 *   the run's quality. A replacement announces the format actually written.
 * - An output whose images were all kept is not rewritten and answers
 *   [ChapterOperationResult.Unchanged]; the engine is never asked about an image already in the
 *   target format.
 * - Progress advances after every image the transformation handles, kept or converted.
 * - The chapter's log lines are [ChapterConversionLog]'s, with origin `maintenance`.
 */
class ImageFormatOperation(
    private val downloads: DownloadedChapterStore,
    private val rewriter: ChapterOutputRewrite,
    private val writer: ImageEncodingWriter,
) : ChapterMaintenanceOperation {
    override val label: String = "Image conversion"

    override fun apply(
        run: ChapterMaintenanceRun,
        chapter: DownloadedChapter,
        progress: (done: Int, total: Int) -> Unit,
        cancelled: () -> Boolean,
    ): ChapterOperationResult {
        val task = task(run)
        val target = task.target
        val tally = ChapterConversionTally()
        val result =
            rewriter.rewrite(
                chapter,
                { entry, input, scratch, interrupted ->
                    val decision =
                        when (val written = writer.write(input, scratch, entry.stem, target, interrupted)) {
                            ImageWriteResult.Kept -> {
                                tally.kept(entry.bytes)
                                OutputRewriteDecision.Keep
                            }

                            is ImageWriteResult.Written -> {
                                tally.written(written.reason, entry.bytes, written.bytes)
                                OutputRewriteDecision.Replace(written.file, written.format)
                            }
                        }
                    progress(entry.index + 1, entry.count)
                    decision
                },
                cancelled,
            )
        if (!result.changed) return ChapterOperationResult.Unchanged
        downloads.measured(chapter.id, result.bytes)
        return ChapterOperationResult.Changed(
            result.previousBytes,
            result.bytes,
            result.replacedFiles,
            "converted to ${task.format.name}, ${result.replacedFiles} images",
            ChapterConversionLog.converted(
                ChapterConversionOrigin.MAINTENANCE,
                chapter.id,
                chapter.mangaTitle,
                chapter.chapterName,
                task.format,
                tally,
            ),
        )
    }

    override fun failureLine(
        run: ChapterMaintenanceRun,
        downloadId: String,
        chapter: DownloadedChapter?,
        code: String,
    ): String =
        ChapterConversionLog.failed(
            ChapterConversionOrigin.MAINTENANCE,
            downloadId,
            chapter?.mangaTitle,
            chapter?.chapterName,
            task(run).format,
            code,
        )

    private fun task(run: ChapterMaintenanceRun): ChapterMaintenanceTask.ImageFormat =
        run.task as? ChapterMaintenanceTask.ImageFormat ?: error("Run ${run.id} is not an image conversion")
}
