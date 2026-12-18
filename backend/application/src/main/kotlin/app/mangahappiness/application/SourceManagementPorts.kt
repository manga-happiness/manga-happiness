package app.mangahappiness.application

import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.lifecycle.RuntimePackageEffect
import app.mangahappiness.domain.models.source.lifecycle.RuntimeSourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceRevisionUsage

/** Package lifecycle and transfer of confirmed artifacts in the private source runtime. */
interface SourcePackageRuntime {
    fun installedSources(): List<RuntimeSourceInstallation>

    /** The effective revisions over [durable], the installations the caller has just read, without reading them again. */
    fun installedSources(durable: List<SourceInstallation>): List<RuntimeSourceInstallation> = installedSources()

    fun usage(): List<SourceRevisionUsage>

    /** Loads a candidate; `reinstall` lets an explicit forced reinstall prepare an equal or older version. */
    fun load(
        operationId: String,
        source: AvailableSource,
        expectedRevision: String?,
        targetRevision: String,
        reinstall: Boolean = false,
        cancelled: () -> Boolean,
    ): RuntimePackageEffect

    fun releaseTransfer(operationId: String) {}

    fun activate(
        operationId: String,
        sourceId: String,
        expectedRevision: String?,
        targetRevision: String,
        hash: String,
    ): RuntimePackageEffect

    fun remove(
        operationId: String,
        sourceId: String,
        expectedRevision: String,
    ): RuntimePackageEffect

    fun discard(
        operationId: String,
        sourceId: String,
        expectedRevision: String?,
        hash: String,
    ): RuntimePackageEffect

    fun effects(operationId: String): List<RuntimePackageEffect>

    fun cancel(operationId: String): List<RuntimePackageEffect>
}

class SourceManagementFailure(
    val code: String,
    val operationId: String? = null,
) : RuntimeException("Source management failed: $code")

fun interface SourceDownloadCleanup {
    /** Called only after durable cancellation and writer settlement. */
    fun clean(job: DownloadJob)
}
