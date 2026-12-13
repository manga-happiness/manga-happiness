package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.runner.InstalledManifestVersion
import app.mangahappiness.domain.models.runner.RunnerEngines
import app.mangahappiness.domain.models.runner.RunnerIneligibility
import app.mangahappiness.domain.models.runner.RunnerReleaseManifest
import app.mangahappiness.domain.models.runner.RunnerVersionRange

/**
 * Which published runner releases this backend may use. A release is offered only inside the
 * [supported] range the backend declares; it is eligible only when it shares a contract level with
 * the backend, the image's Node, Chromium and (when the release declares it) impit satisfy its
 * engines and it supports the manifest version of every installed source.
 */
class RunnerReleaseBusinessService(
    val supported: RunnerVersionRange = SUPPORTED_RANGE,
) {
    /** Whether [manifest] is offered at all. */
    fun offered(manifest: RunnerReleaseManifest): Boolean = manifest.version.semantic && supported.contains(manifest.version)

    /** Why [manifest] cannot be used, or null when it is eligible. Checks run in a fixed order. */
    fun ineligibility(
        manifest: RunnerReleaseManifest,
        contractLevels: Collection<String>,
        engines: RunnerEngines?,
        installed: Collection<InstalledManifestVersion>,
    ): RunnerIneligibility? {
        if (manifest.contract.none { it in contractLevels }) return RunnerIneligibility(RunnerIneligibility.CONTRACT)
        if (engines == null) return RunnerIneligibility(RunnerIneligibility.ENGINES_UNKNOWN)
        if (!manifest.node.contains(engines.node)) {
            return RunnerIneligibility(RunnerIneligibility.NODE, required = manifest.node.text)
        }
        if (!manifest.chromium.contains(engines.chromium)) {
            return RunnerIneligibility(RunnerIneligibility.CHROMIUM, required = manifest.chromium.text)
        }
        manifest.impit?.let { range ->
            if (engines.impit?.let(range::contains) != true) {
                return RunnerIneligibility(RunnerIneligibility.IMPIT, required = range.text)
            }
        }
        installed
            .sortedBy { it.sourceId }
            .firstOrNull { it.manifestVersion !in manifest.manifestVersions }
            ?.let { blocking ->
                return RunnerIneligibility(
                    RunnerIneligibility.MANIFEST_VERSION,
                    sourceId = blocking.sourceId,
                    sourceName = blocking.sourceName,
                    required = blocking.manifestVersion.toString(),
                )
            }
        return null
    }

    companion object {
        /** Runner versions this backend build understands. */
        val SUPPORTED_RANGE: RunnerVersionRange = checkNotNull(RunnerVersionRange.parse(">=1.0.0 <2.0.0"))
    }
}
