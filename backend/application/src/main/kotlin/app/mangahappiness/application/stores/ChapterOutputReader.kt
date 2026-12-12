package app.mangahappiness.application.stores

import app.mangahappiness.application.models.OutputImage
import app.mangahappiness.application.models.ReaderImageContent
import app.mangahappiness.domain.models.download.DownloadedChapter

/**
 * Reads the final outputs of downloaded chapters. Only the output at the chapter's relative path
 * under the download root whose manifest names the downloaded chapter and validates is read; links
 * and junctions are never followed, and nothing else in the download directory is ever listed or
 * opened.
 */
interface ChapterOutputReader {
    /** The images of [chapter]'s output in reading order, or null when it is missing, foreign or invalid. */
    fun images(chapter: DownloadedChapter): List<OutputImage>?

    /** Opens image [index] after checking it against the manifest; null when it no longer validates. */
    fun open(
        chapter: DownloadedChapter,
        index: Int,
    ): ReaderImageContent?
}
