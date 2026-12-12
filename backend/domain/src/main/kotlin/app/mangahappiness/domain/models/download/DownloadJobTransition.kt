package app.mangahappiness.domain.models.download

data class DownloadJobTransition(
    val job: DownloadJob,
    val target: JobStatus,
)
