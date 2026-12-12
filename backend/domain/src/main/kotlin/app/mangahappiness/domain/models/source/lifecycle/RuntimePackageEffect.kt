package app.mangahappiness.domain.models.source.lifecycle

data class RuntimePackageEffect(
    val operationId: String,
    val sourceId: String,
    val step: PackageEffectStep,
    val state: PackageEffectState,
    val revision: Long,
    val preparedHash: String?,
    val installation: RuntimeSourceInstallation?,
    val errorCode: String?,
)
