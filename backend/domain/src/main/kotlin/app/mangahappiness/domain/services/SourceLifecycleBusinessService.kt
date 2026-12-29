package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceCodeVersion
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceLifecycleOperation
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationPhase
import app.mangahappiness.domain.models.source.lifecycle.SourceUpdateRejection
import app.mangahappiness.domain.models.source.repository.RepositoryOffer
import app.mangahappiness.domain.models.source.repository.SourceRepository

object SourceLifecycleBusinessService {
    const val SOURCE_NEEDS_NEWER_APP = "SOURCE_NEEDS_NEWER_APP"

    /** First SDK whose hosts run automatic browser tasks (the `browserAutomation` capability). */
    const val BROWSER_AUTOMATION_SDK = "1.2.0"

    /**
     * Whether a manifest may declare its [capabilities] with [minimumSdk], as the SDK's static check:
     * `browserAutomation` needs a minimum SDK of at least [BROWSER_AUTOMATION_SDK], so installing such a
     * source on an older runner is blocked by [supportsSdk].
     */
    fun declaresSupportedCapabilities(
        capabilities: Map<String, Boolean>,
        minimumSdk: String?,
    ): Boolean =
        capabilities["browserAutomation"] != true ||
            (minimumSdk != null && SourceCodeVersion.isValid(minimumSdk) && !SourceCodeVersion.isNewer(BROWSER_AUTOMATION_SDK, minimumSdk))

    fun supportsSdk(
        minimumSdk: String?,
        activeSdk: String?,
    ): Boolean =
        minimumSdk == null ||
            (activeSdk != null && SourceCodeVersion.isValid(activeSdk) && !SourceCodeVersion.isNewer(minimumSdk, activeSdk))

    fun compatibilityError(
        source: AvailableSource,
        activeSdk: String?,
    ): String? =
        when {
            !source.compatible -> source.compatibilityError ?: "INCOMPATIBLE_SOURCE"
            !supportsSdk(source.descriptor.minimumSdk, activeSdk) -> SOURCE_NEEDS_NEWER_APP
            else -> null
        }

    /**
     * Offers a newer version. The installed version comparison is repeated here because cached offers may predate the
     * installation.
     */
    fun offersUpdate(
        source: AvailableSource,
        installed: SourceInstallation,
    ): Boolean = source.newerThanInstalled && source.descriptor.version != installed.source.descriptor.version

    /** The updates of [installed] among [offers], only from its registered repository, newest first. */
    fun updates(
        installed: SourceInstallation,
        offers: Collection<RepositoryOffer>,
    ): List<RepositoryOffer> =
        offers
            .filter {
                it.repositoryId == installed.repositoryId &&
                    it.source.descriptor.id == installed.sourceId &&
                    offersUpdate(it.source, installed)
            }.sortedWith { left, right ->
                val a = left.source.descriptor.version
                val b = right.source.descriptor.version
                when {
                    SourceCodeVersion.isNewer(a, b) -> -1
                    SourceCodeVersion.isNewer(b, a) -> 1
                    else -> left.id.compareTo(right.id)
                }
            }

    /**
     * The update the server may start by itself for [installed]: the newest compatible one. There is none
     * while an operation of the source is open, nor for a package whose latest attempt failed or was
     * cancelled, which only a person tries again. [operations] are those of the source, oldest first.
     */
    fun automaticUpdate(
        installed: SourceInstallation,
        offers: Collection<RepositoryOffer>,
        operations: Collection<SourceLifecycleOperation>,
    ): RepositoryOffer? {
        if (operations.any { !it.phase.terminal }) return null
        val offer = updates(installed, offers).firstOrNull { it.source.compatible } ?: return null
        val latest = operations.lastOrNull { it.target?.hash == offer.source.hash }?.phase
        return offer.takeIf { latest != SourceOperationPhase.FAILED && latest != SourceOperationPhase.CANCELLED }
    }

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
