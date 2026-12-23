package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.ArchiveImage
import app.mangahappiness.application.models.ChapterVerification
import app.mangahappiness.application.models.ChapterVerificationStatus
import app.mangahappiness.application.models.CopyState
import app.mangahappiness.application.models.OutputImage
import app.mangahappiness.application.models.ReaderImageContent
import app.mangahappiness.application.models.StoredChapterArchive
import app.mangahappiness.application.ports.ChapterArchives
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.domain.models.download.DownloadedChapter
import java.io.OutputStream

/**
 * Reads outputs through [reader], following the ones that moved to another folder after the caller
 * took their record: when the output is not where [DownloadedChapter.relativePath] says, [current]
 * answers the chapter as it is recorded now (null when it is in the same place), and the reading is
 * tried there. So a folder can be renamed, or a chapter moved, while it is being read.
 */
class CurrentChapterOutputReader(
    private val reader: LocalChapterOutputReader,
    private val current: (DownloadedChapter) -> DownloadedChapter?,
) : ChapterOutputReader,
    ChapterArchives {
    override fun images(chapter: DownloadedChapter): List<OutputImage>? = following(chapter, reader::images)

    override fun open(
        chapter: DownloadedChapter,
        index: Int,
    ): ReaderImageContent? = following(chapter) { reader.open(it, index) }

    override fun verify(chapter: DownloadedChapter): ChapterVerification {
        val verification = reader.verify(chapter)
        if (verification.status != ChapterVerificationStatus.UNREADABLE) return verification
        return current(chapter)?.let(reader::verify) ?: verification
    }

    override fun inspect(chapter: DownloadedChapter): CopyState {
        val state = reader.inspect(chapter)
        return if (state == CopyState.MISSING) current(chapter)?.let(reader::inspect) ?: state else state
    }

    override fun stored(chapter: DownloadedChapter): StoredChapterArchive? = if (chapter.cbz) following(chapter, reader::stored) else null

    override fun write(
        chapter: DownloadedChapter,
        output: OutputStream,
        cancelled: () -> Boolean,
        images: Sequence<ArchiveImage>,
    ) {
        // Checked before the first byte: a CBZ already being written cannot start again.
        reader.write(following(chapter) { place -> place.takeIf { reader.images(it) != null } } ?: chapter, output, cancelled, images)
    }

    private fun <T : Any> following(
        chapter: DownloadedChapter,
        read: (DownloadedChapter) -> T?,
    ): T? {
        var place = chapter
        // Another move may come between the answer and the reading, so a new place is tried as well.
        repeat(MAX_MOVES) {
            read(place)?.let { return it }
            // Asking waits for a rename in progress; when it failed, the output is again where it was.
            place = current(place) ?: return read(place)
        }
        return read(place)
    }

    private companion object {
        const val MAX_MOVES = 5
    }
}
