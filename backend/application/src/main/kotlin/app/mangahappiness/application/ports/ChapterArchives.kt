package app.mangahappiness.application.ports

import app.mangahappiness.application.models.ArchiveImage
import app.mangahappiness.application.models.StoredChapterArchive
import app.mangahappiness.domain.models.download.DownloadedChapter
import java.io.OutputStream

/**
 * Whole downloaded chapters as CBZ files for delivery (OPDS acquisition). Nothing is stored: a CBZ
 * output is read as it is, and any other chapter is written straight to the response by the single
 * CBZ writer, with its `ComicInfo.xml` and without the platform manifest.
 */
interface ChapterArchives {
    /** The stored CBZ of [chapter] when its output is a CBZ that validates against its manifest; null otherwise. */
    fun stored(chapter: DownloadedChapter): StoredChapterArchive?

    /**
     * Writes [chapter] as a CBZ to [output] (left open): [images] in order, then the `ComicInfo.xml`
     * its manifest declares. Fails when the output no longer validates, and stops when [cancelled].
     */
    fun write(
        chapter: DownloadedChapter,
        output: OutputStream,
        cancelled: () -> Boolean,
        images: Sequence<ArchiveImage>,
    )
}
