package app.mangahappiness.domain.models.source.lifecycle

import app.mangahappiness.domain.models.source.AvailableSource

data class SourceInstallation(
    val sourceId: String,
    val revision: String,
    val originKind: SourceOriginKind,
    val repositoryId: String?,
    val originUrl: String?,
    val source: AvailableSource,
    val installedAt: Long,
    val status: InstallationStatus = InstallationStatus.READY,
    val operationId: String? = null,
    val errorCode: String? = null,
) {
    init {
        require(source.descriptor.id == sourceId && revision.isNotBlank())
    }
}
