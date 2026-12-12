package app.mangahappiness.domain.models.source.lifecycle

import app.mangahappiness.domain.models.source.SourceDescriptor

data class RuntimeSourceInstallation(
    val descriptor: SourceDescriptor,
    val revision: String,
    val hash: String,
    val manifestVersion: Long,
    val packageVersion: Long,
    val compatible: Boolean,
    val activationOperationId: String?,
    val errorCode: String?,
)
