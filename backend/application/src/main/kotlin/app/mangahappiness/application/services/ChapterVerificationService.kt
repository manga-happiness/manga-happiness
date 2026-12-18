package app.mangahappiness.application.services

import app.mangahappiness.application.QueueFailure
import app.mangahappiness.application.models.ChapterVerification
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.application.stores.DownloadedChapterStore

/**
 * The explicit check of a downloaded chapter's files against every SHA-256 of its manifest. Outputs
 * are hashed when promoted and then only here, when a curator asks: a mismatch is reported, never
 * acted on, so the chapter stays readable until it is downloaded again.
 */
class ChapterVerificationService(
    private val downloads: DownloadedChapterStore,
    private val outputs: ChapterOutputReader,
) {
    fun verify(downloadId: String): ChapterVerification {
        val chapter = downloads.downloaded(downloadId) ?: throw QueueFailure(DOWNLOADED_CHAPTER_NOT_FOUND)
        return outputs.verify(chapter)
    }

    companion object {
        const val DOWNLOADED_CHAPTER_NOT_FOUND = "DOWNLOADED_CHAPTER_NOT_FOUND"
    }
}
