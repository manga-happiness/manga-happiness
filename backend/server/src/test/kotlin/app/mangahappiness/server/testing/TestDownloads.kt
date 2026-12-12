package app.mangahappiness.server.testing

import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import java.nio.file.Path

/**
 * Registers the downloaded chapter a completed [job] produced at [output] (under [root], the real
 * download folder), as the queue does when the job completes.
 */
internal fun TestComponents.registerDownload(
    job: DownloadJob,
    root: Path,
    output: Path,
): DownloadedChapter =
    get(DownloadedChapterStore::class.java)
        .register(
            DownloadedChapter(
                job.id,
                job.libraryId,
                job.chapterKey,
                job.sourceId,
                job.mangaId,
                job.chapterId,
                job.chapterNumber,
                job.mangaTitle,
                job.chapterName,
                root.relativize(output).joinToString("/"),
                OutputFormat.of(job.options.saveAsCbz),
                job.outputFileCount,
                0,
                DownloadOrigin.DOWNLOADED,
                job.updatedAt,
            ),
        ).chapter
