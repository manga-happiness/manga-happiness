package app.mangahappiness.domain.models.download

data class QueueSnapshot(
    val jobs: List<DownloadJob>,
    val pages: Map<String, List<DownloadPage>>,
    val cursor: Long,
)
