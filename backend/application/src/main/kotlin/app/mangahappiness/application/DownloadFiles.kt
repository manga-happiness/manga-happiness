package app.mangahappiness.application

import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.models.StoredPage
import app.mangahappiness.domain.models.download.DownloadPage

class FileFailure(
    val code: String,
) : RuntimeException("Download storage: $code")

interface DownloadFiles {
    /**
     * Announces that [page] is about to be downloaded by its operation, before it is submitted, so
     * an adapter can stream the bytes straight into the page's staging file. Optional.
     */
    fun expect(page: DownloadPage) {}

    fun receive(
        page: DownloadPage,
        image: SourceImage,
        cancelled: () -> Boolean,
    ): StoredPage

    fun verify(page: DownloadPage): Boolean

    fun discardPartials(jobId: String)
}
