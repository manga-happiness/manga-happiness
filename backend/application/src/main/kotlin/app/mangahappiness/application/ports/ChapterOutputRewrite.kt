package app.mangahappiness.application.ports

import app.mangahappiness.application.models.ContainerConversionResult
import app.mangahappiness.application.models.OutputRewriteResult
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat

/**
 * Rewrites the existing output of a downloaded chapter, keeping its identity: the same downloaded
 * chapter id, the same number and order of images and the same manifest except what the operation
 * changes. [rewrite] keeps the path and format (a folder stays a folder, a CBZ stays a CBZ) and only
 * changes the `name`, `bytes` and `checksum` of the replaced images; a replaced image keeps its
 * `NNNNNN__NNNNNN` prefix and only changes extension. [convertContainer] keeps every image byte and
 * only moves the output to the other container, changing `options.saveAsCbz` and the path's `.cbz`.
 *
 * Every operation (1) validates the current output against its own manifest, (2) builds the new one
 * in a private work folder of the download volume, (3) validates it with the validation used at
 * promotion and (4) puts it in place: [rewrite] swaps it atomically (a CBZ by one atomic replace, a
 * folder by a durable swap marker and two renames), [convertContainer] moves it next to the original
 * under a durable marker and commits by updating the downloaded chapter; the startup recovery
 * completes or undoes either after an interruption. Right before that step, holding the
 * [DownloadedChapterGuard] of the chapter, it re-reads the downloaded chapter and checks that the
 * output is still the one it started from.
 *
 * Every failure, cancellation or stop before that step leaves the original output served and
 * intact and removes the work folder; nothing partial ever appears among the outputs of the library.
 * Failures are `FileFailure` (with [CHAPTER_CHANGED] when the chapter was deleted, replaced or
 * rewritten meanwhile, [REWRITE_IN_PROGRESS] while another rewrite of the chapter runs, `CANCELLED`,
 * [INVALID_REPLACEMENT] for a replacement that breaks the rules above, [TARGET_OCCUPIED] when
 * something is already where the other container would go, or the validation codes), I/O
 * exceptions, or whatever the transformation or commit threw.
 */
interface ChapterOutputRewrite {
    /**
     * Rewrites [chapter]'s output with [transformation]; [cancelled] is checked between images,
     * passed to the transformation and checked once more right before the swap. Returns the
     * outcome; an output whose images were all kept is not rewritten.
     */
    fun rewrite(
        chapter: DownloadedChapter,
        transformation: OutputEntryTransformation,
        cancelled: () -> Boolean,
    ): OutputRewriteResult

    /**
     * Rewrites the `ComicInfo.xml` of [chapter]'s output with the work name [series], keeping every other
     * field and every image byte, by the same swap as [rewrite]. An output that already has that name,
     * or has no `ComicInfo.xml`, is not rewritten.
     */
    fun retitle(
        chapter: DownloadedChapter,
        series: String,
        cancelled: () -> Boolean,
    ): OutputRewriteResult

    /**
     * Moves [chapter]'s output to the [target] container (`chapter.format != target`, or
     * `IllegalArgumentException`): the same images, bytes and order, the same `ComicInfo.xml`, and
     * the manifest with only `options.saveAsCbz` changed, at the same name with `.cbz` added or
     * removed. [progress] sees each image written (`done` of `total`, the manifest's file count) and
     * [cancelled] is checked between buffers and once more under the guard.
     *
     * Holding the chapter's guard, once the new output is in its place, it calls [commit] with the
     * new relative path and size: the conditional update of the downloaded chapter, and the point
     * where the chapter switches. When [commit] returns false (the chapter changed) or throws, the
     * new output is deleted and the original stays served ([CHAPTER_CHANGED], or the exception).
     * After the commit the old output is deleted; a failure there still returns the result, with
     * [ContainerConversionResult.oldOutputRemoved] false.
     */
    fun convertContainer(
        chapter: DownloadedChapter,
        target: OutputFormat,
        progress: (done: Int, total: Int) -> Unit,
        cancelled: () -> Boolean,
        commit: (relativePath: String, bytes: Long) -> Boolean,
    ): ContainerConversionResult

    companion object {
        /** The downloaded chapter no longer exists, moved or was rewritten while its output was rebuilt. */
        const val CHAPTER_CHANGED = "CHAPTER_CHANGED"

        /** Another rewrite of the same downloaded chapter is running; nothing was changed. */
        const val REWRITE_IN_PROGRESS = "REWRITE_IN_PROGRESS"

        /** A transformation returned a replacement that is not a regular image file of its scratch folder in the announced format. */
        const val INVALID_REPLACEMENT = "INVALID_REPLACEMENT"

        /** A file, folder or link already exists where the output in the other container would go; nothing was deleted. */
        const val TARGET_OCCUPIED = "TARGET_OCCUPIED"
    }
}
