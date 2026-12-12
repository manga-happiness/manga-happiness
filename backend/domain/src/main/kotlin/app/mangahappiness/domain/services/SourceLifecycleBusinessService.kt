package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceLifecycleOperation
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationPhase
import app.mangahappiness.domain.models.source.lifecycle.SourceUpdateRejection
import app.mangahappiness.domain.models.source.repository.SourceRepository

object SourceLifecycleBusinessService {
    /**
     * Offers a newer version. The installed version comparison is repeated here because cached offers may predate the
     * installation.
     */
    fun offersUpdate(
        source: AvailableSource,
        installed: SourceInstallation,
    ): Boolean = source.newerThanInstalled && source.descriptor.version != installed.source.descriptor.version

    /** Whether the offer comes from the installation's registered origin, the only one allowed to replace it. */
    fun fromRegisteredOrigin(
        source: AvailableSource,
        repository: SourceRepository,
        installed: SourceInstallation,
    ): Boolean =
        source.descriptor.id == installed.sourceId &&
            repository.id == installed.repositoryId &&
            (repository.url == installed.originUrl || installed.originUrl in repository.previousUrls)

    /** A forced reinstall ignores the version order but never the registered origin. */
    fun reinstallRejection(
        source: AvailableSource,
        repository: SourceRepository,
        installed: SourceInstallation,
    ): SourceUpdateRejection? = if (fromRegisteredOrigin(source, repository, installed)) null else SourceUpdateRejection.ORIGIN_CONFLICT

    fun updateRejection(
        source: AvailableSource,
        repository: SourceRepository,
        installed: SourceInstallation,
    ): SourceUpdateRejection? =
        when {
            !fromRegisteredOrigin(source, repository, installed) -> {
                SourceUpdateRejection.ORIGIN_CONFLICT
            }

            !offersUpdate(source, installed) -> {
                SourceUpdateRejection.VERSION_NOT_NEWER
            }

            else -> {
                null
            }
        }

    fun canCancel(operation: SourceLifecycleOperation): Boolean =
        operation.phase in
            setOf(
                SourceOperationPhase.PREPARING,
                SourceOperationPhase.WAITING_FOR_DOWNLOADS,
                SourceOperationPhase.WAITING_FOR_RUNTIME,
            )
}
