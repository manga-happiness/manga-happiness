package app.mangahappiness.domain.models.download

data class QueueEvent(
    val cursor: Long,
    val kind: String,
    val jobId: String?,
    val createdAt: Long,
)
