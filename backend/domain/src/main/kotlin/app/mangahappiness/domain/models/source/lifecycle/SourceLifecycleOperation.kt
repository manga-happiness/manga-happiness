package app.mangahappiness.domain.models.source.lifecycle

import app.mangahappiness.domain.models.source.AvailableSource

data class SourceLifecycleOperation(
    val id: String,
    val sourceId: String,
    val kind: SourceOperationKind,
    val phase: SourceOperationPhase,
    val expectedInstallationRevision: String?,
    val targetRevision: String?,
    val target: AvailableSource?,
    val repositoryId: String?,
    val originUrl: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val revision: Long = 1,
    val preparedHash: String? = null,
    val errorCode: String? = null,
    val cancelRequested: Boolean = false,
    val selectedOfferId: String? = null,
)
