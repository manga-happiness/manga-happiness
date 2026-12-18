package app.mangahappiness.application.services

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.SourceDownloadCleanup
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceManagementChanges
import app.mangahappiness.application.SourceManagementFailure
import app.mangahappiness.application.SourcePackageRuntime
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.SourceCatalogStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.application.stores.SourcePackageStore
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.lifecycle.InstallationStatus
import app.mangahappiness.domain.models.source.lifecycle.PackageEffectState
import app.mangahappiness.domain.models.source.lifecycle.PackageEffectStep
import app.mangahappiness.domain.models.source.lifecycle.RuntimePackageEffect
import app.mangahappiness.domain.models.source.lifecycle.RuntimeSourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceLifecycleOperation
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationKind
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationPhase
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import app.mangahappiness.domain.models.source.lifecycle.SourceRevisionUsage
import app.mangahappiness.domain.models.source.lifecycle.SourceUpdateRejection
import app.mangahappiness.domain.services.SourceLifecycleBusinessService
import java.util.UUID

/** Durable intent precedes every private runtime effect. Retrying a tick is safe after a lost response. */
class SourceLifecycleService(
    private val catalog: SourceCatalogStore,
    private val storage: SourceInstallationStore,
    private val runtime: SourcePackageRuntime,
    private val queue: QueueStore,
    private val packages: SourcePackageStore,
    private val invalidate: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val nextRevision: () -> String = { UUID.randomUUID().toString() },
    private val writers: (String) -> List<String> = { emptyList() },
    private val cleanup: SourceDownloadCleanup? = null,
    private val cancelWork: (DownloadJob) -> Unit = {},
    private val changes: SourceManagementChanges = SourceManagementChanges {},
    private val activeSdk: () -> String? = { null },
) {
    /**
     * The installed sources with their shown status. The installations and the admission barriers are
     * read together, once, and the effective revisions are compared with that same read.
     */
    fun installations(): List<SourceInstallation> {
        val (installations, barriers) = storage.read { storage.installations() to storage.barriers().associateBy { it.sourceId } }
        val effective =
            if (installations.any { it.status == InstallationStatus.READY }) {
                effectiveRevisions(installations)
            } else {
                null
            }
        // A runner speaking another protocol version, or answering outside the contract, is shown as
        // an incompatible runner instead of an installation that silently keeps waiting.
        val incompatible = (effective?.exceptionOrNull() as? SourceFailure)?.code?.takeIf { it in RUNNER_VERSION_CODES }
        return installations.map { installed ->
            if (barriers[installed.sourceId]?.kind == SourceOperationKind.UNINSTALL) {
                installed.copy(status = InstallationStatus.RECONCILING, errorCode = null)
            } else if (installed.status == InstallationStatus.READY &&
                !matches(effective?.getOrNull()?.get(installed.sourceId), installed.revision, installed.source.hash)
            ) {
                if (incompatible != null) {
                    installed.copy(status = InstallationStatus.INCOMPATIBLE, errorCode = incompatible)
                } else {
                    installed.copy(status = InstallationStatus.PENDING, errorCode = "RUNTIME_INSTALLATION_PENDING")
                }
            } else {
                installed
            }
        }
    }

    fun operations(): List<SourceLifecycleOperation> = storage.operations()

    fun operation(id: String): SourceLifecycleOperation =
        storage.operation(id) ?: throw SourceManagementFailure("SOURCE_OPERATION_NOT_FOUND")

    fun install(
        offerId: String,
        catalogRevision: Long,
        operationId: String,
    ): SourceLifecycleOperation {
        storage.operation(operationId)?.let { previous ->
            if (previous.kind != SourceOperationKind.INSTALL ||
                previous.selectedOfferId != offerId
            ) {
                throw SourceManagementFailure("SOURCE_OPERATION_CONFLICT", operationId)
            }
            return previous
        }
        return start(offerId, catalogRevision, operationId, null)
    }

    fun update(
        sourceId: String,
        expectedRevision: String,
        offerId: String,
        catalogRevision: Long,
        operationId: String,
    ): SourceLifecycleOperation = replace(SourceOperationKind.UPDATE, sourceId, expectedRevision, offerId, catalogRevision, operationId)

    /**
     * Forced reinstall: replaces the installation with the registered origin's current offer even when its version is
     * equal or older and its package hash changed. It follows the update gate (downloads, runner activation).
     */
    fun reinstall(
        sourceId: String,
        expectedRevision: String,
        offerId: String,
        catalogRevision: Long,
        operationId: String,
    ): SourceLifecycleOperation = replace(SourceOperationKind.REINSTALL, sourceId, expectedRevision, offerId, catalogRevision, operationId)

    private fun replace(
        kind: SourceOperationKind,
        sourceId: String,
        expectedRevision: String,
        offerId: String,
        catalogRevision: Long,
        operationId: String,
    ): SourceLifecycleOperation {
        storage.operation(operationId)?.let { previous ->
            if (previous.kind != kind || previous.sourceId != sourceId ||
                previous.expectedInstallationRevision != expectedRevision ||
                previous.selectedOfferId != offerId
            ) {
                throw SourceManagementFailure("SOURCE_OPERATION_CONFLICT", operationId)
            }
            return previous
        }
        val installed = storage.installation(sourceId) ?: throw SourceManagementFailure("SOURCE_NOT_INSTALLED")
        if (installed.revision != expectedRevision) throw SourceManagementFailure("STALE_SOURCE_REVISION")
        return start(offerId, catalogRevision, operationId, installed, kind)
    }

    private fun start(
        offerId: String,
        catalogRevision: Long,
        operationId: String,
        installed: SourceInstallation?,
        replacement: SourceOperationKind = SourceOperationKind.UPDATE,
    ): SourceLifecycleOperation {
        if (!Regex("[A-Za-z0-9_.:-]{1,128}").matches(operationId)) throw SourceManagementFailure("INVALID_ARGUMENT")
        val offer = catalog.offer(offerId) ?: throw SourceManagementFailure("SOURCE_OFFER_EXPIRED")
        if (offer.catalogRevision != catalogRevision) throw SourceManagementFailure("SOURCE_OFFER_EXPIRED")
        val repository = catalog.repository(offer.repositoryId) ?: throw SourceManagementFailure("REPOSITORY_NOT_FOUND")
        val source = offer.source
        val kind = if (installed == null) SourceOperationKind.INSTALL else replacement
        storage.operation(operationId)?.let { previous ->
            if (previous.kind != kind || previous.sourceId != source.descriptor.id || previous.target != source ||
                previous.originUrl != repository.url ||
                previous.expectedInstallationRevision != installed?.revision
            ) {
                throw SourceManagementFailure("SOURCE_OPERATION_CONFLICT", operationId)
            }
            return previous
        }
        SourceLifecycleBusinessService.compatibilityError(source, activeSdk())?.let { throw SourceManagementFailure(it) }
        if (installed == null && storage.installation(source.descriptor.id) != null) throw SourceManagementFailure("SOURCE_ID_CONFLICT")
        if (installed != null) {
            val rejection =
                if (kind == SourceOperationKind.REINSTALL) {
                    SourceLifecycleBusinessService.reinstallRejection(source, repository, installed)
                } else {
                    SourceLifecycleBusinessService.updateRejection(source, repository, installed)
                }
            when (rejection) {
                SourceUpdateRejection.ORIGIN_CONFLICT -> throw SourceManagementFailure("SOURCE_ORIGIN_CONFLICT")
                SourceUpdateRejection.VERSION_NOT_NEWER -> throw SourceManagementFailure("SOURCE_VERSION_NOT_NEWER")
                null -> Unit
            }
        }
        val time = now()
        val operation =
            SourceLifecycleOperation(
                operationId,
                source.descriptor.id,
                kind,
                SourceOperationPhase.PREPARING,
                installed?.revision,
                nextRevision(),
                source,
                repository.id,
                repository.url,
                time,
                time,
                selectedOfferId = offerId,
            )
        if (!storage.beginOperation(operation)) throw SourceManagementFailure("SOURCE_OPERATION_CONFLICT", operationId)
        changes.changed()
        return operation
    }

    fun uninstall(
        sourceId: String,
        expectedRevision: String,
        operationId: String,
    ): SourceLifecycleOperation {
        if (!Regex("[A-Za-z0-9_.:-]{1,128}").matches(operationId)) throw SourceManagementFailure("INVALID_ARGUMENT")
        storage.operation(operationId)?.let { prior ->
            if (prior.kind != SourceOperationKind.UNINSTALL || prior.sourceId != sourceId ||
                prior.expectedInstallationRevision != expectedRevision
            ) {
                throw SourceManagementFailure("SOURCE_OPERATION_CONFLICT", operationId)
            }
            return prior
        }
        val installed = storage.installation(sourceId) ?: throw SourceManagementFailure("SOURCE_NOT_INSTALLED")
        if (installed.revision != expectedRevision) throw SourceManagementFailure("STALE_SOURCE_REVISION")
        val time = now()
        val requested =
            SourceLifecycleOperation(
                operationId,
                sourceId,
                SourceOperationKind.UNINSTALL,
                SourceOperationPhase.REMOVING,
                expectedRevision,
                null,
                null,
                installed.repositoryId,
                installed.originUrl,
                time,
                time,
            )
        if (!storage.beginOperation(requested)) throw SourceManagementFailure("SOURCE_OPERATION_CONFLICT", operationId)
        invalidate(sourceId)
        changes.changed()
        return requested
    }

    fun cleanupJobs(operation: SourceLifecycleOperation) = storage.cleanupJobs(operation.id)

    fun blockers(operation: SourceLifecycleOperation): List<DownloadJob> {
        if (operation.phase.terminal) return emptyList()
        return queue.unfinished().filter { it.sourceId == operation.sourceId }
    }

    fun runtimeBlockers(id: String): List<SourceRevisionUsage> = runtimeBlockers(operation(id))

    fun runtimeBlockers(operation: SourceLifecycleOperation): List<SourceRevisionUsage> {
        if (!operation.kind.replacesInstallation || operation.phase != SourceOperationPhase.WAITING_FOR_DOWNLOADS) {
            return emptyList()
        }
        return try {
            runtime.usage().filter { it.sourceId == operation.sourceId && it.activeLeases > 0 }
        } catch (_: SourceFailure) {
            emptyList()
        }
    }

    fun writerBlockers(operation: SourceLifecycleOperation): List<String> =
        if (operation.phase.terminal) emptyList() else writers(operation.sourceId)

    fun cancel(
        id: String,
        expectedRevision: Long,
    ): SourceLifecycleOperation {
        val operation = operation(id)
        if (operation.revision != expectedRevision) throw SourceManagementFailure("STALE_SOURCE_OPERATION", id)
        if (operation.phase.terminal) return operation
        if (!SourceLifecycleBusinessService.canCancel(operation)) {
            throw SourceManagementFailure("SOURCE_OPERATION_NOT_CANCELLABLE", id)
        }
        return save(operation.copy(cancelRequested = true))
    }

    @Synchronized
    fun reconcile() {
        val operations = storage.operations().filterNot { it.phase.terminal }
        val bySource = operations.associateBy { it.sourceId }
        val installed = storage.installations()
        for (operation in operations.filter { it.kind == SourceOperationKind.INSTALL }) advance(operation)
        // Read again after the install advances above, which may have activated new revisions.
        val effective = if (installed.isEmpty()) Result.success(emptyMap()) else effectiveRevisions(storage.installations())
        for (installation in installed) {
            reconcileInstallation(installation, bySource[installation.sourceId], effective)
        }
        for (operation in operations.filter { it.kind != SourceOperationKind.INSTALL }) advance(operation)
        val referenced = storage.installations().mapTo(mutableSetOf()) { it.source.hash }
        storage.operations().filterNot { it.phase.terminal }.mapNotNullTo(referenced) { it.target?.hash }
        packages.collect(referenced)
    }

    private fun advance(operation: SourceLifecycleOperation) {
        try {
            when (operation.kind) {
                SourceOperationKind.INSTALL -> installOffline(operation)
                SourceOperationKind.UPDATE, SourceOperationKind.REINSTALL -> advanceUpdate(operation)
                SourceOperationKind.UNINSTALL -> advanceUninstall(operation)
            }
        } catch (failure: SourceFailure) {
            recordFailure(operation, failure)
        }
    }

    /** The effective revisions over [installations], read by the caller just before. */
    private fun effectiveRevisions(installations: List<SourceInstallation>): Result<Map<String, RuntimeSourceInstallation>> =
        try {
            Result.success(runtime.installedSources(installations).associateBy { it.descriptor.id })
        } catch (failure: SourceFailure) {
            Result.failure(failure)
        }

    private fun matches(
        effective: RuntimeSourceInstallation?,
        revision: String,
        hash: String,
    ): Boolean = effective?.revision == revision && effective.hash == hash && effective.compatible

    private fun reconcileInstallation(
        installed: SourceInstallation,
        operation: SourceLifecycleOperation?,
        effective: Result<Map<String, RuntimeSourceInstallation>>,
    ) {
        val active = effective.getOrNull()?.get(installed.sourceId)
        val compatibility = (effective.exceptionOrNull() as? SourceFailure)?.code
        val status =
            when {
                operation?.kind == SourceOperationKind.UNINSTALL -> InstallationStatus.RECONCILING
                matches(active, installed.revision, installed.source.hash) -> InstallationStatus.READY
                active != null -> InstallationStatus.RECONCILING
                else -> InstallationStatus.PENDING
            }
        var error = if (status == InstallationStatus.PENDING) "RUNTIME_INSTALLATION_PENDING" else null
        var result = status
        if (status == InstallationStatus.PENDING && compatibility in RUNNER_VERSION_CODES) {
            result = InstallationStatus.INCOMPATIBLE
            error = compatibility
        } else if (effective.isSuccess && status == InstallationStatus.PENDING) {
            try {
                error = loadInstalled(installed) ?: error
                if (error != "RUNTIME_INSTALLATION_PENDING") result = InstallationStatus.INCOMPATIBLE
            } catch (failure: SourceFailure) {
                if (!failure.retryable) {
                    error = failure.code
                    result = InstallationStatus.INCOMPATIBLE
                }
            }
        } else if (effective.isFailure && status == InstallationStatus.PENDING && installed.status == InstallationStatus.INCOMPATIBLE) {
            result = installed.status
            error = installed.errorCode
        } else if (status == InstallationStatus.RECONCILING && operation == null && active != null &&
            (active.revision != installed.revision || active.hash != installed.source.hash)
        ) {
            try {
                replaceUnknownRevision(installed, active)?.let { rejection ->
                    result = InstallationStatus.INCOMPATIBLE
                    error = rejection
                }
            } catch (failure: SourceFailure) {
                if (!failure.retryable) {
                    error = failure.code
                    result = InstallationStatus.INCOMPATIBLE
                }
            }
        }
        val next = installed.copy(status = result, errorCode = error)
        if (next != installed && storage.replaceInstallation(next, installed.revision)) {
            invalidate(installed.sourceId)
            changes.changed()
        }
    }

    private fun loadInstalled(installed: SourceInstallation): String? {
        val id = "load-" + UUID.nameUUIDFromBytes((installed.sourceId + "/" + installed.revision).toByteArray(Charsets.UTF_8))
        val known = effects(id)
        val activation = known.firstOrNull { it.step == PackageEffectStep.ACTIVATE }
        if (activation != null) {
            val error = activation.rejection("SOURCE_ACTIVATION_FAILED")
            if (error != null) runCatching { runtime.discard(id, installed.sourceId, null, installed.source.hash) }
            return error
        }
        val load =
            known.firstOrNull { it.step == PackageEffectStep.PREPARE }
                ?: runtime.load(id, installed.source, null, installed.revision) { false }
        if (load.state == PackageEffectState.SUCCEEDED) {
            runtime.releaseTransfer(id)
            runtime.activate(id, installed.sourceId, null, installed.revision, installed.source.hash)
        } else if (load.rejection("SOURCE_PREPARATION_FAILED") != null) {
            releaseTransfer(id)
        }
        return load.rejection("SOURCE_PREPARATION_FAILED")
    }

    /**
     * The runner holds a revision of an installed source that no lifecycle operation owns, for example one kept in its
     * volume after the business database was recreated. The durable installation is authoritative: its package is
     * prepared over the unknown revision and activated once no download lease uses the source.
     */
    private fun replaceUnknownRevision(
        installed: SourceInstallation,
        active: RuntimeSourceInstallation,
    ): String? {
        val key = installed.sourceId + "/" + active.revision + "/" + installed.revision
        val id = "sync-" + UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8))
        val known = effects(id)
        val activation = known.firstOrNull { it.step == PackageEffectStep.ACTIVATE }
        if (activation != null) {
            val error = activation.rejection("SOURCE_ACTIVATION_FAILED")
            if (error != null) runCatching { runtime.discard(id, installed.sourceId, active.revision, installed.source.hash) }
            return error
        }
        val load =
            known.firstOrNull { it.step == PackageEffectStep.PREPARE }
                ?: runtime.load(id, installed.source, active.revision, installed.revision, reinstall = true) { false }
        val failure = load.rejection("SOURCE_PREPARATION_FAILED")
        if (failure != null) {
            releaseTransfer(id)
            return failure
        }
        if (load.state != PackageEffectState.SUCCEEDED) return null
        runtime.releaseTransfer(id)
        if (runtime.usage().none { it.sourceId == installed.sourceId && it.activeLeases > 0 }) {
            runtime.activate(id, installed.sourceId, active.revision, installed.revision, installed.source.hash)
        }
        return null
    }

    private fun installOffline(operation: SourceLifecycleOperation) {
        if (operation.cancelRequested) {
            cancelBeforeActivation(operation)
            return
        }
        val target = requireNotNull(operation.target)
        ensureSdk(target)
        packages.publish(operation.id, target) { cancelled(operation.id) }
        packages.releaseStaging(operation.id)
        if (!cancelled(operation.id)) {
            ensureSdk(target)
            completeActivation(operation, InstallationStatus.PENDING, "RUNTIME_INSTALLATION_PENDING")
        }
    }

    private fun advanceUpdate(operation: SourceLifecycleOperation) {
        if (operation.cancelRequested) {
            cancelBeforeActivation(operation)
            return
        }
        val target = requireNotNull(operation.target)
        val revision = requireNotNull(operation.targetRevision)
        var current = operation
        if (current.phase != SourceOperationPhase.ACTIVATING) ensureSdk(target)
        if (current.preparedHash != target.hash) {
            packages.publish(operation.id, target) { cancelled(operation.id) }
            packages.releaseStaging(operation.id)
            if (cancelled(operation.id)) return
            current = save(current.copy(preparedHash = target.hash))
        }
        val active = runtimeInstallationWhenEligible(current) ?: return
        if (matches(active, revision, target.hash) && active.activationOperationId == operation.id) {
            completeActivation(current, InstallationStatus.READY, null)
            return
        }
        if (active.revision != current.expectedInstallationRevision) {
            throw SourceFailure("STALE_SOURCE_REVISION", true)
        }

        val known = effects(current.id)
        val activation = known.firstOrNull { it.step == PackageEffectStep.ACTIVATE }
        if (activation != null) {
            val failure = activation.rejection("SOURCE_ACTIVATION_FAILED")
            if (failure != null) rejectUpdate(current, target.hash, failure)
            return
        }
        val load =
            known.firstOrNull { it.step == PackageEffectStep.PREPARE }
                ?: runtime.load(current.id, target, active.revision, revision, current.kind == SourceOperationKind.REINSTALL) {
                    cancelled(current.id)
                }
        val failure = load.rejection("SOURCE_PREPARATION_FAILED")
        if (failure != null) {
            releaseTransfer(current.id)
            save(current.copy(phase = SourceOperationPhase.FAILED, errorCode = failure))
            return
        }
        if (load.state != PackageEffectState.SUCCEEDED) return
        runtime.releaseTransfer(current.id)
        if (runtime.usage().any { it.sourceId == current.sourceId && it.activeLeases > 0 }) {
            if (current.phase != SourceOperationPhase.ACTIVATING) {
                save(current.copy(phase = SourceOperationPhase.WAITING_FOR_DOWNLOADS, errorCode = null))
            }
            return
        }
        if (current.phase != SourceOperationPhase.ACTIVATING) {
            current = save(current.copy(phase = SourceOperationPhase.ACTIVATING, errorCode = null))
        }
        if (current.phase == SourceOperationPhase.ACTIVATING && !current.cancelRequested) {
            runtime.activate(current.id, current.sourceId, active.revision, revision, target.hash)
        }
    }

    private fun runtimeInstallationWhenEligible(operation: SourceLifecycleOperation): RuntimeSourceInstallation? {
        val activationRequested = operation.phase == SourceOperationPhase.ACTIVATING
        if (!activationRequested && operation(operation.id).let { blockers(it).isNotEmpty() || writerBlockers(it).isNotEmpty() }) {
            save(operation.copy(phase = SourceOperationPhase.WAITING_FOR_DOWNLOADS, errorCode = null))
            return null
        }
        val active = runtime.installedSources().firstOrNull { it.descriptor.id == operation.sourceId }
        if (active == null && !activationRequested) {
            save(operation.copy(phase = SourceOperationPhase.WAITING_FOR_RUNTIME, errorCode = "RUNTIME_INSTALLATION_PENDING"))
        }
        return active
    }

    private fun rejectUpdate(
        operation: SourceLifecycleOperation,
        hash: String,
        error: String,
    ) {
        runCatching { runtime.discard(operation.id, operation.sourceId, operation.expectedInstallationRevision, hash) }
        save(operation.copy(phase = SourceOperationPhase.FAILED, errorCode = error))
    }

    private fun cancelBeforeActivation(operation: SourceLifecycleOperation) {
        packages.releaseStaging(operation.id)
        val hash = operation.preparedHash
        if (operation.kind.replacesInstallation && hash != null) {
            runCatching {
                val known = effects(operation.id)
                if (known.any { it.state == PackageEffectState.RUNNING || it.state == PackageEffectState.RECONCILING }) {
                    runtime.cancel(operation.id)
                }
                if (known.any { it.step == PackageEffectStep.PREPARE && it.state == PackageEffectState.SUCCEEDED }) {
                    runtime.discard(operation.id, operation.sourceId, operation.expectedInstallationRevision, hash)
                }
            }
            releaseTransfer(operation.id)
        }
        save(operation.copy(phase = SourceOperationPhase.CANCELLED, errorCode = null))
    }

    private fun releaseTransfer(id: String) {
        runCatching { runtime.releaseTransfer(id) }
    }

    private fun cancelled(id: String): Boolean = storage.operation(id)?.cancelRequested == true

    private fun ensureSdk(source: AvailableSource) {
        if (!SourceLifecycleBusinessService.supportsSdk(source.descriptor.minimumSdk, activeSdk())) {
            throw SourceFailure(SourceLifecycleBusinessService.SOURCE_NEEDS_NEWER_APP)
        }
    }

    private fun effects(id: String): List<RuntimePackageEffect> =
        try {
            runtime.effects(id)
        } catch (failure: SourceFailure) {
            if (failure.code == "PACKAGE_OPERATION_NOT_FOUND") emptyList() else throw failure
        }

    private fun RuntimePackageEffect.rejection(fallback: String): String? =
        if (state in setOf(PackageEffectState.FAILED, PackageEffectState.CANCELLED)) errorCode ?: fallback else null

    private fun completeActivation(
        operation: SourceLifecycleOperation,
        status: InstallationStatus,
        error: String?,
    ) {
        if (storage.completeActivation(
                operation.copy(
                    phase = SourceOperationPhase.SUCCEEDED,
                    revision = operation.revision + 1,
                    updatedAt = now(),
                    errorCode = null,
                ),
                SourceInstallation(
                    operation.sourceId,
                    requireNotNull(operation.targetRevision),
                    SourceOriginKind.REPOSITORY,
                    operation.repositoryId,
                    operation.originUrl,
                    requireNotNull(operation.target),
                    now(),
                    status,
                    operation.id,
                    error,
                ),
            )
        ) {
            invalidate(operation.sourceId)
            changes.changed()
        }
    }

    private fun recordFailure(
        operation: SourceLifecycleOperation,
        failure: SourceFailure,
    ) {
        val current = operation(operation.id)
        if (current.phase.terminal) return
        if (current.cancelRequested && failure.code == "CANCELLED") {
            cancelBeforeActivation(current)
            return
        }
        val phase =
            when {
                current.kind == SourceOperationKind.UNINSTALL -> SourceOperationPhase.CLEANUP_PENDING

                current.phase == SourceOperationPhase.ACTIVATING -> current.phase

                current.kind.replacesInstallation && current.preparedHash != null &&
                    (failure.retryable || failure.code in RUNNER_VERSION_CODES) -> SourceOperationPhase.WAITING_FOR_RUNTIME

                failure.retryable -> current.phase

                else -> SourceOperationPhase.FAILED
            }
        if (phase == SourceOperationPhase.FAILED) packages.releaseStaging(current.id)
        save(current.copy(phase = phase, errorCode = failure.code))
    }

    private fun advanceUninstall(operation: SourceLifecycleOperation) {
        val pending = storage.cleanupJobs(operation.id).filter { !it.complete }
        for (intent in pending) {
            val job = queue.job(intent.jobId) ?: continue
            try {
                cancelWork(job)
            } catch (failure: SourceFailure) {
                if (!failure.retryable && failure.code != "RUNTIME_UNAVAILABLE" && failure.code !in RUNNER_VERSION_CODES) throw failure
            }
        }
        if (writerBlockers(operation(operation.id)).isNotEmpty()) return
        var cleanupError: String? = null
        for (intent in pending) {
            val job = queue.job(intent.jobId) ?: throw SourceManagementFailure("CLEANUP_JOB_MISSING", operation.id)
            try {
                (cleanup ?: throw FileFailure("CLEANUP_UNAVAILABLE")).clean(job)
                storage.saveCleanup(intent.copy(complete = true, errorCode = null))
                changes.changed()
            } catch (failure: FileFailure) {
                cleanupError = failure.code
                if (intent.errorCode != failure.code) {
                    storage.saveCleanup(intent.copy(errorCode = failure.code))
                    changes.changed()
                }
            } catch (_: java.io.IOException) {
                cleanupError = "CLEANUP_STORAGE_FAILED"
                if (intent.errorCode != cleanupError) {
                    storage.saveCleanup(intent.copy(errorCode = cleanupError))
                    changes.changed()
                }
            }
        }
        if (cleanupError != null) {
            save(operation.copy(phase = SourceOperationPhase.CLEANUP_PENDING, errorCode = cleanupError))
            return
        }
        var removal = effects(operation.id).firstOrNull { it.step == PackageEffectStep.REMOVE }
        if (removal == null || removal.state in setOf(PackageEffectState.FAILED, PackageEffectState.RECONCILING)) {
            removal = runtime.remove(operation.id, operation.sourceId, requireNotNull(operation.expectedInstallationRevision))
        }
        if (removal.state == PackageEffectState.SUCCEEDED && runtime.installedSources().none { it.descriptor.id == operation.sourceId }) {
            invalidate(operation.sourceId)
            storage.completeRemoval(
                operation.copy(phase = SourceOperationPhase.SUCCEEDED, revision = operation.revision + 1, updatedAt = now()),
            )
            changes.changed()
        } else if (removal.state in setOf(PackageEffectState.FAILED, PackageEffectState.RECONCILING)) {
            save(operation.copy(phase = SourceOperationPhase.CLEANUP_PENDING, errorCode = removal.errorCode ?: "CLEANUP_PENDING"))
        }
    }

    private fun save(operation: SourceLifecycleOperation): SourceLifecycleOperation {
        val current = operation(operation.id)
        if (current.revision != operation.revision || current == operation) return current
        val changed = operation.copy(revision = operation.revision + 1, updatedAt = now())
        if (!storage.saveOperation(changed, operation.revision)) return operation(operation.id)
        changes.changed()
        return changed
    }

    private companion object {
        /** The runner is another version: wrong protocol major or payloads outside the contract. */
        val RUNNER_VERSION_CODES = setOf("INCOMPATIBLE_VERSION", "RUNNER_CONTRACT_VIOLATION")
    }
}
