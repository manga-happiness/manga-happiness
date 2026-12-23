package app.mangahappiness.application

import app.mangahappiness.application.models.ChapterMetadata
import app.mangahappiness.application.models.ChapterOutput
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage

interface ChapterProcessor {
    /**
     * Builds the output of [job] from its [pages] and promotes it into the work folder [folder], which
     * the caller keeps from being renamed until the downloaded chapter is registered.
     */
    fun process(
        job: DownloadJob,
        pages: List<DownloadPage>,
        metadata: ChapterMetadata = ChapterMetadata.fromJob(job),
        folder: String = ChapterFolders.unregistered(job),
        cancelled: () -> Boolean,
    ): ChapterOutput
}
