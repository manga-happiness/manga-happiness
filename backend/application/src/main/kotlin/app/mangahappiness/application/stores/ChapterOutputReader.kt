package app.mangahappiness.application.stores

import app.mangahappiness.application.models.ChapterVerification
import app.mangahappiness.application.models.CopyState
import app.mangahappiness.application.models.OutputImage
import app.mangahappiness.application.models.ReaderImageContent
import app.mangahappiness.domain.models.download.DownloadedChapter

/**
 * Reads the final outputs of downloaded chapters. Only the output at the chapter's relative path
 * under the download root whose manifest names the downloaded chapter and matches its structure is
 * read; links and junctions are never followed, and nothing else in the download directory is ever
 * listed or opened. The SHA-256 checksums of an output were checked when it was promoted; reading
 * never hashes its files again, only [verify] and [inspect] do, when asked.
 */
interface ChapterOutputReader {
    /** The images of [chapter]'s output in reading order, or null when it is missing, foreign or invalid. */
    fun images(chapter: DownloadedChapter): List<OutputImage>?

    /** Opens image [index] when it still has the manifest's name and size; null when it no longer does. */
    fun open(
        chapter: DownloadedChapter,
        index: Int,
    ): ReaderImageContent?

    /** Reads every file of [chapter]'s output and compares it with the SHA-256 its manifest declares. */
    fun verify(chapter: DownloadedChapter): ChapterVerification

    /**
     * What the output of [chapter] is as a copy that may be deleted: like [verify], but telling files that
     * are damaged or missing from a storage that could not be read.
     */
    fun inspect(chapter: DownloadedChapter): CopyState
}
