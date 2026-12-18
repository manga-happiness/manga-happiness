package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourcePackageRuntime
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.lifecycle.InstallationStatus
import app.mangahappiness.domain.models.source.lifecycle.PackageEffectState
import app.mangahappiness.domain.models.source.lifecycle.PackageEffectStep
import app.mangahappiness.domain.models.source.lifecycle.RuntimePackageEffect
import app.mangahappiness.domain.models.source.lifecycle.RuntimeSourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceRevisionUsage
import app.mangahappiness.domain.services.SourceLifecycleBusinessService
import app.mangahappiness.infrastructure.distribution.FileSourcePackageStore
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.runtime.client.RunnerRevision
import app.mangahappiness.infrastructure.runtime.process.RunnerPackageVerifier
import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisor
import app.mangahappiness.infrastructure.runtime.process.RunnerVerification
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * Package lifecycle of the runtime over durable installations. The effective revision of a source
 * is its durable `READY` installation, overridden by a revision this process activated and not yet
 * recorded; the runner is never asked which sources it has. Preparation verifies the stored
 * revision in a disposable `verify-package` process; activation and removal only change the
 * effective revision here, and removal (or a replaced revision) is revoked in the running runner,
 * when there is one. With the runner stopped nothing needs releasing. Effects are kept in memory:
 * after a backend restart the lifecycle prepares again, which is idempotent.
 */
class RuntimeSourcePackageAdapter(
    private val packages: FileSourcePackageStore,
    private val installations: SourceInstallationStore,
    private val verifier: RunnerPackageVerifier,
    private val supervisor: RunnerSupervisor? = null,
    private val requestTimeout: Duration = Duration.ofSeconds(120),
) : SourcePackageRuntime {
    private val effects = ConcurrentHashMap<String, MutableList<RuntimePackageEffect>>()
    private val activated = ConcurrentHashMap<String, RuntimeSourceInstallation>()
    private val removed = ConcurrentHashMap<String, String>()

    override fun installedSources(): List<RuntimeSourceInstallation> = installedSources(installations.installations())

    override fun installedSources(durable: List<SourceInstallation>): List<RuntimeSourceInstallation> =
        guarded {
            supervisor?.incompatibility()?.let { throw SourceFailure(it) }
            effective(durable).values.toList()
        }

    override fun usage(): List<SourceRevisionUsage> =
        guarded {
            val reply = supervisor?.current()?.request("usage", buildJsonObject {}, requestTimeout) ?: return@guarded emptyList()
            ((reply as? JsonObject)?.get("revisions") as? JsonArray ?: throw SourceFailure("INVALID_PAYLOAD")).map { value ->
                SourceRevisionUsage(
                    text(value, "sourceId"),
                    text(value, "sourceRevision"),
                    integral(value.path("activeLeases")) ?: throw SourceFailure("INVALID_PAYLOAD"),
                    bool(value.path("draining")) ?: throw SourceFailure("INVALID_PAYLOAD"),
                )
            }
        }

    override fun load(
        operationId: String,
        source: AvailableSource,
        expectedRevision: String?,
        targetRevision: String,
        reinstall: Boolean,
        cancelled: () -> Boolean,
    ): RuntimePackageEffect =
        guarded {
            if (cancelled()) throw SourceFailure("CANCELLED")
            val manifest = manifest(source)
            val step = PackageEffectStep.PREPARE
            val outcome = verifier.verify(source.hash, source.packageVersion, manifest)
            val effect =
                when (outcome) {
                    is RunnerVerification.Verified -> {
                        RuntimePackageEffect(
                            operationId,
                            source.descriptor.id,
                            step,
                            PackageEffectState.SUCCEEDED,
                            1,
                            source.hash,
                            installation(source, targetRevision, operationId, manifest),
                            null,
                        )
                    }

                    is RunnerVerification.Rejected -> {
                        RuntimePackageEffect(
                            operationId,
                            source.descriptor.id,
                            step,
                            PackageEffectState.FAILED,
                            1,
                            source.hash,
                            null,
                            outcome.code,
                        )
                    }
                }
            record(effect)
        }

    override fun activate(
        operationId: String,
        sourceId: String,
        expectedRevision: String?,
        targetRevision: String,
        hash: String,
    ): RuntimePackageEffect =
        guarded {
            val prepared =
                effects[operationId]?.lastOrNull {
                    it.step == PackageEffectStep.PREPARE && it.state == PackageEffectState.SUCCEEDED && it.preparedHash == hash
                }
            val installation = prepared?.installation?.takeIf { it.revision == targetRevision && it.descriptor.id == sourceId }
            val current = effective()[sourceId]
            val effect =
                when {
                    installation == null -> {
                        effect(
                            operationId,
                            sourceId,
                            PackageEffectStep.ACTIVATE,
                            PackageEffectState.FAILED,
                            hash,
                            null,
                            "SOURCE_NOT_PREPARED",
                        )
                    }

                    !SourceLifecycleBusinessService.supportsSdk(installation.descriptor.minimumSdk, supervisor?.sdkVersion()) -> {
                        effect(
                            operationId,
                            sourceId,
                            PackageEffectStep.ACTIVATE,
                            PackageEffectState.FAILED,
                            hash,
                            null,
                            SourceLifecycleBusinessService.SOURCE_NEEDS_NEWER_APP,
                        )
                    }

                    expectedRevision != null && current != null && current.revision != expectedRevision &&
                        current.revision != targetRevision -> {
                        effect(
                            operationId,
                            sourceId,
                            PackageEffectStep.ACTIVATE,
                            PackageEffectState.FAILED,
                            hash,
                            null,
                            "STALE_SOURCE_REVISION",
                        )
                    }

                    else -> {
                        removed.remove(sourceId)
                        activated[sourceId] = installation
                        // The running runner loads the new revision on its next operation, which drains the old one.
                        effect(operationId, sourceId, PackageEffectStep.ACTIVATE, PackageEffectState.SUCCEEDED, hash, installation, null)
                    }
                }
            record(effect)
        }

    override fun remove(
        operationId: String,
        sourceId: String,
        expectedRevision: String,
    ): RuntimePackageEffect =
        guarded {
            val connection = supervisor?.current()
            if (connection != null) {
                connection.request(
                    "revoke-revision",
                    buildJsonObject {
                        put("operationId", operationId)
                        put("sourceId", sourceId)
                        put("revision", effective()[sourceId]?.revision ?: expectedRevision)
                        put("uninstall", true)
                    },
                    requestTimeout,
                )
                connection.forget(sourceId)
            }
            activated.remove(sourceId)
            removed[sourceId] = expectedRevision
            record(effect(operationId, sourceId, PackageEffectStep.REMOVE, PackageEffectState.SUCCEEDED, null, null, null))
        }

    override fun discard(
        operationId: String,
        sourceId: String,
        expectedRevision: String?,
        hash: String,
    ): RuntimePackageEffect =
        guarded {
            // A verified revision left nothing behind: its process is already gone.
            if (activated[sourceId]?.let { it.hash == hash && it.activationOperationId == operationId } == true) {
                activated.remove(sourceId)
            }
            record(effect(operationId, sourceId, PackageEffectStep.DISCARD, PackageEffectState.SUCCEEDED, hash, null, null))
        }

    override fun effects(operationId: String): List<RuntimePackageEffect> =
        effects[operationId]?.let { synchronized(it) { it.toList() } } ?: throw SourceFailure("PACKAGE_OPERATION_NOT_FOUND")

    override fun cancel(operationId: String): List<RuntimePackageEffect> =
        effects[operationId]?.let { synchronized(it) { it.toList() } } ?: emptyList()

    /** The revision a runner generation loads for [sourceId], when it is the effective one. */
    fun revision(
        sourceId: String,
        revision: String,
    ): RunnerRevision? {
        val installed = effective()[sourceId]?.takeIf { it.revision == revision && it.compatible } ?: return null
        val source =
            installations.installation(sourceId)?.source?.takeIf { it.hash == installed.hash }
                ?: prepared(sourceId, installed)
                ?: return null
        return RunnerRevision(sourceId, revision, installed.hash, installed.packageVersion, manifest(source))
    }

    /**
     * Effective revisions over [durable] (by default read now): the activated override, else the durable
     * `READY` installation; removed ones excluded.
     */
    private fun effective(durable: List<SourceInstallation> = installations.installations()): Map<String, RuntimeSourceInstallation> {
        val result = linkedMapOf<String, RuntimeSourceInstallation>()
        for (installed in durable) {
            val override = activated[installed.sourceId]
            if (override != null) {
                if (installed.status == InstallationStatus.READY && override.revision == installed.revision &&
                    override.hash == installed.source.hash
                ) {
                    activated.remove(installed.sourceId, override)
                }
                result[installed.sourceId] = override
            } else if (installed.status == InstallationStatus.READY) {
                result[installed.sourceId] =
                    RuntimeSourceInstallation(
                        installed.source.descriptor.copy(sourceRevision = installed.revision),
                        installed.revision,
                        installed.source.hash,
                        installed.source.manifestVersion,
                        installed.source.packageVersion,
                        true,
                        installed.operationId,
                        null,
                    )
            }
        }
        activated.forEach { (sourceId, override) -> result.putIfAbsent(sourceId, override) }
        val present = durable.mapTo(mutableSetOf()) { it.sourceId }
        removed.keys.retainAll(present)
        removed.forEach { (sourceId, revision) -> if (result[sourceId]?.revision == revision) result.remove(sourceId) }
        return result
    }

    /** The prepared offer of an activated revision whose durable row is not written yet. */
    private fun prepared(
        sourceId: String,
        installed: RuntimeSourceInstallation,
    ): AvailableSource? =
        installations
            .operations()
            .firstOrNull { it.id == installed.activationOperationId && it.sourceId == sourceId }
            ?.target
            ?.takeIf { it.hash == installed.hash }

    /** The source manifest of an offer: the one its reference carries, else the stored package's declaration. */
    private fun manifest(source: AvailableSource): JsonObject {
        val declared = runCatching { JsonValues.parse(source.reference.json) }.getOrNull()?.path("manifest") as? JsonObject
        if (declared != null) return declared
        return packages.read(source.hash) { content ->
            (listOf(content.manifest) + content.sources).filterIsInstance<JsonObject>().firstOrNull {
                (it["id"] as? JsonPrimitive)?.content == source.descriptor.id
            }
        } ?: throw SourceFailure("INVALID_SOURCE_PACKAGE")
    }

    private fun installation(
        source: AvailableSource,
        revision: String,
        operationId: String,
        manifest: JsonObject,
    ): RuntimeSourceInstallation =
        RuntimeSourceInstallation(
            InstalledManifest.descriptor(manifest).copy(sourceRevision = revision),
            revision,
            source.hash,
            integral(manifest["manifestVersion"]) ?: source.manifestVersion,
            source.packageVersion,
            true,
            operationId,
            null,
        )

    private fun effect(
        operationId: String,
        sourceId: String,
        step: PackageEffectStep,
        state: PackageEffectState,
        hash: String?,
        installation: RuntimeSourceInstallation?,
        error: String?,
    ) = RuntimePackageEffect(operationId, sourceId, step, state, 1, hash, installation, error)

    private fun record(effect: RuntimePackageEffect): RuntimePackageEffect {
        val list = effects.computeIfAbsent(effect.operationId) { mutableListOf() }
        synchronized(list) {
            list.removeIf { it.step == effect.step }
            list += effect.copy(revision = (list.maxOfOrNull { it.revision } ?: 0) + 1)
            if (effects.size > MAX_OPERATIONS) effects.keys.firstOrNull { it != effect.operationId }?.let(effects::remove)
            return list.last()
        }
    }

    /** The field [key] of an object, or null when missing (or [this] is not an object). */
    private fun JsonElement?.path(key: String): JsonElement? = (this as? JsonObject)?.get(key)

    private fun integral(value: JsonElement?): Long? = (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

    private fun bool(value: JsonElement?): Boolean? = (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

    private fun text(
        value: JsonElement?,
        field: String,
    ): String {
        val text = value.path(field) as? JsonPrimitive
        if (text == null || !text.isString || text.content.isBlank()) throw SourceFailure("INVALID_PAYLOAD")
        return text.content
    }

    private fun <T> guarded(block: () -> T): T =
        try {
            block()
        } catch (error: SourceFailure) {
            throw error
        } catch (_: java.io.IOException) {
            throw SourceFailure("RUNTIME_UNAVAILABLE", true)
        } catch (_: IllegalArgumentException) {
            throw SourceFailure("INVALID_PAYLOAD")
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw SourceFailure("RUNTIME_UNAVAILABLE", true)
        }

    private companion object {
        const val MAX_OPERATIONS = 1000
    }
}
