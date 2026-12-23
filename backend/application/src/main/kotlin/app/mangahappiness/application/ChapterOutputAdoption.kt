package app.mangahappiness.application

import app.mangahappiness.application.models.AdoptedChapter
import app.mangahappiness.application.models.ChapterMetadata
import app.mangahappiness.application.models.StagedImportItem
import app.mangahappiness.domain.models.download.DownloadJob

/**
 * Turns received chapter files into a final platform output: every image is accepted only by its
 * real header and copied in natural order, long images are split by the options of [adopt]'s job
 * (which describes the processing only and is never stored), and the
 * folder or CBZ with its manifest is promoted atomically into the given work folder. The received files themselves are never
 * served. Failures throw [FileFailure] and leave no promoted output.
 */
interface ChapterOutputAdoption {
    fun adopt(
        job: DownloadJob,
        sessionId: String,
        item: StagedImportItem,
        metadata: ChapterMetadata = ChapterMetadata.fromJob(job),
        folder: String = ChapterFolders.unregistered(job),
        cancelled: () -> Boolean = { false },
    ): AdoptedChapter

    /** Deletes what an adoption for [downloadId] promoted or staged when no downloaded chapter records it. */
    fun discardUnregistered(downloadId: String)
}
