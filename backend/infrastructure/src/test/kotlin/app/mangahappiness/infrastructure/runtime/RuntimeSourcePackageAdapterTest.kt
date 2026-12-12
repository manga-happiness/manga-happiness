package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.domain.models.source.lifecycle.InstallationStatus
import app.mangahappiness.domain.models.source.lifecycle.PackageEffectState
import app.mangahappiness.domain.models.source.lifecycle.PackageEffectStep
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import app.mangahappiness.infrastructure.runtime.process.RunnerProcess
import app.mangahappiness.infrastructure.runtime.process.RunnerProcessLauncher
import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisorState
import app.mangahappiness.infrastructure.runtime.process.SystemRunnerProcessLauncher
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.SourceRepositories
import app.mangahappiness.infrastructure.storage.WithPersistence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/**
 * Package lifecycle over durable installations with the real runner: a disposable
 * `verify-package` process checks a stored revision before activation, the effective revision is
 * the durable one (or the one this process activated), and removal revokes in a running runner
 * only.
 */
@Timeout(90)
@WithPersistence
class RuntimeSourcePackageAdapterTest {
    @TempDir lateinit var directory: Path

    private val starts = AtomicInteger()
    private val counting =
        object : RunnerProcessLauncher {
            private val system = SystemRunnerProcessLauncher()

            override fun start(
                command: List<String>,
                environment: Map<String, String>,
                directory: Path,
            ): RunnerProcess {
                starts.incrementAndGet()
                return system.start(command, environment, directory)
            }
        }

    @Test
    fun `a verified revision is activated without the long lived runner and removal revokes only a running runner`() {
        val installations = SourceRepositories(PersistenceFixture(directory.resolve("business.sqlite")))
        RunnerHarness(directory.resolve("runner"), installations, launcher = counting).use { harness ->
            val packages = harness.packageRuntime
            assertEquals(emptyList<Any>(), packages.installedSources())

            // A package whose exports differ from its declared manifest is refused by the verification.
            val module = Files.readString(RunnerHarness.projectRoot.resolve("packages/extractor-runner/test/kotlin-source.mjs"))
            val forged =
                RunnerHarness.store(
                    harness.packagesRoot,
                    module =
                        module.replace(
                            "export const manifest = fixture.manifest;",
                            "export const manifest = { ...fixture.manifest, version: '9.9.9' };",
                        ),
                )
            val refused = packages.load("op-bad", forged, null, "rev-bad") { false }
            assertEquals(PackageEffectStep.PREPARE, refused.step)
            assertEquals(PackageEffectState.FAILED, refused.state)
            assertNotNull(refused.errorCode)
            assertEquals("SOURCE_NOT_PREPARED", packages.activate("op-bad", "test.kotlin", null, "rev-bad", forged.hash).errorCode)

            // The installation is pending until its revision is verified and activated.
            val source = RunnerHarness.store(harness.packagesRoot)
            installations.createInstallation(
                SourceInstallation(
                    "test.kotlin",
                    "rev-1",
                    SourceOriginKind.LOCAL_BUNDLED,
                    null,
                    null,
                    source,
                    1,
                    InstallationStatus.PENDING,
                ),
            )
            assertEquals(emptyList<Any>(), packages.installedSources())
            val prepared = packages.load("op-1", source, null, "rev-1") { false }
            assertEquals(PackageEffectState.SUCCEEDED, prepared.state)
            assertEquals("test.kotlin", prepared.installation?.descriptor?.id)
            assertEquals(RunnerSupervisorState.STOPPED, harness.supervisor.state, "verification never starts the long-lived runner")
            assertEquals(0, starts.get())
            val activated = packages.activate("op-1", "test.kotlin", null, "rev-1", source.hash)
            assertEquals(PackageEffectState.SUCCEEDED, activated.state)
            val effective = packages.installedSources().single()
            assertEquals("rev-1", effective.revision)
            assertEquals("op-1", effective.activationOperationId)
            assertEquals(listOf(PackageEffectStep.PREPARE, PackageEffectStep.ACTIVATE), packages.effects("op-1").map { it.step })
            assertEquals("PACKAGE_OPERATION_NOT_FOUND", assertThrows(SourceFailure::class.java) { packages.effects("unknown") }.code)
            assertEquals(emptyList<Any>(), packages.usage(), "a stopped runner holds no revision")

            // The runner loads the activated revision on demand from the store.
            assertEquals(
                "Wire round trip",
                harness.runtime
                    .search("test.kotlin", 1, "x", emptyMap())
                    .items
                    .single()
                    .title,
            )
            assertEquals(1, starts.get())
            assertTrue(packages.usage().any { it.sourceId == "test.kotlin" && it.revision == "rev-1" })

            // Removal revokes the revision in the running runner; afterwards the source is gone.
            val removed = packages.remove("op-remove", "test.kotlin", "rev-1")
            assertEquals(PackageEffectState.SUCCEEDED, removed.state)
            assertEquals(emptyList<Any>(), packages.installedSources())
            assertTrue(packages.usage().none { it.sourceId == "test.kotlin" })
            assertEquals(
                "SOURCE_UNAVAILABLE",
                assertThrows(SourceFailure::class.java) {
                    harness.runtime.search("test.kotlin", 1, "x", emptyMap())
                }.code,
            )

            // With the runner stopped, a removal needs no runner at all.
            installations.removeInstallation("test.kotlin", "rev-1")
            installations.createInstallation(
                SourceInstallation("test.kotlin", "rev-2", SourceOriginKind.LOCAL_BUNDLED, null, null, source, 1),
            )
            assertEquals("rev-2", packages.installedSources().single().revision, "a durable ready installation is effective at once")
            harness.supervisor.stop()
            packages.remove("op-remove-2", "test.kotlin", "rev-2")
            assertEquals(RunnerSupervisorState.STOPPED, harness.supervisor.state)
            assertEquals(1, starts.get())
            assertEquals(emptyList<Any>(), packages.installedSources())
        }
    }
}
