package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ChapterOutputAdoption
import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.AdoptedChapter
import app.mangahappiness.application.models.ChapterMetadata
import app.mangahappiness.application.models.StagedImportItem
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.source.SourceReference

/**
 * Adopts the files of an import item with the same pieces a download uses: each image is copied
 * into the job's staging folder by [LocalDownloadFiles] (type from its header only), then
 * [LocalChapterProcessor] splits by the job's options, writes the manifest with the chapter identity,
 * validates and promotes the folder or CBZ atomically. The staged copies go away afterwards; the
 * received files stay in the session until it is reported or discarded.
 */
class LocalChapterOutputAdoption(
    private val imports: LocalChapterImportFiles,
    private val files: LocalDownloadFiles,
    private val processor: LocalChapterProcessor,
) : ChapterOutputAdoption {
    override fun adopt(
        job: DownloadJob,
        sessionId: String,
        item: StagedImportItem,
        metadata: ChapterMetadata,
        folder: String,
        cancelled: () -> Boolean,
    ): AdoptedChapter {
        try {
            val pages =
                imports.images(sessionId, item).use { opened ->
                    if (opened.images.isEmpty()) throw FileFailure(LocalChapterImportFiles.NO_IMAGES)
                    opened.images.mapIndexed { index, image ->
                        val id = "imported-${index + 1}"
                        // The reference only marks the page as imported; it is never sent to a source.
                        val page =
                            DownloadPage(
                                job.id,
                                id,
                                index,
                                SourceReference(job.sourceId, id, """{"imported":${index + 1}}"""),
                                operationId = "import-${index + 1}",
                            )
                        val stored = image.open().use { files.adopt(page, it, cancelled) }
                        page.copy(
                            status = PageStatus.COMPLETE,
                            fileName = stored.fileName,
                            contentType = stored.contentType,
                            bytes = stored.bytes,
                            checksum = stored.checksum,
                        )
                    }
                }
            return AdoptedChapter(pages, processor.process(job, pages, metadata, folder, cancelled))
        } finally {
            files.removeJob(job.id)
        }
    }

    override fun discardUnregistered(downloadId: String) {
        processor.discardUnregistered(downloadId)
        files.removeJob(downloadId)
    }
}
