package app.mangahappiness.application

import app.mangahappiness.application.models.ChapterMetadata
import app.mangahappiness.application.models.ChapterOutput
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage

interface ChapterProcessor {
    fun process(
        job: DownloadJob,
        pages: List<DownloadPage>,
        metadata: ChapterMetadata = ChapterMetadata.fromJob(job),
        cancelled: () -> Boolean,
    ): ChapterOutput
}
