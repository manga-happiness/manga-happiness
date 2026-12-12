package app.mangahappiness.domain.models.source.lifecycle

data class SourceJobCleanup(
    val operationId: String,
    val jobId: String,
    val cancelledRevision: Long,
    val complete: Boolean,
    val errorCode: String?,
)
