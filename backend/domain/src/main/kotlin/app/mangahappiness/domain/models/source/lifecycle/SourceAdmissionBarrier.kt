package app.mangahappiness.domain.models.source.lifecycle

data class SourceAdmissionBarrier(
    val sourceId: String,
    val operationId: String,
    val kind: SourceOperationKind,
)
