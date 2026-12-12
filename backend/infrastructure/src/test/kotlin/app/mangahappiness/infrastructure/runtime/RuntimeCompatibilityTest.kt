package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.models.RuntimeCompatibility
import app.mangahappiness.application.models.RuntimeCompatibilityState
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import app.mangahappiness.infrastructure.runtime.process.FakeLauncher
import app.mangahappiness.infrastructure.runtime.process.FakeRunner
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.SourceRepositories
import app.mangahappiness.infrastructure.storage.WithPersistence
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** Public compatibility of the runner and what it means for installed sources. */
@Timeout(15)
@WithPersistence
class RuntimeCompatibilityTest {
    @TempDir lateinit var directory: Path

    private fun harness(launcher: FakeLauncher): RunnerHarness {
        val installations = SourceRepositories(PersistenceFixture(directory.resolve("business.sqlite")))
        val harness = RunnerHarness(directory.resolve("runner"), installations, launcher = launcher)
        val source = RunnerHarness.store(harness.packagesRoot)
        installations.createInstallation(
            SourceInstallation("test.kotlin", "injected", SourceOriginKind.LOCAL_BUNDLED, null, null, source, 1),
        )
        return harness
    }

    @Test
    fun `a stopped runner is neither unavailable nor incompatible and its installations stay ready`() {
        harness(FakeLauncher()).use { harness ->
            assertEquals(RuntimeCompatibility(RuntimeCompatibilityState.STOPPED), harness.runtime.compatibility())
            assertEquals(
                "injected",
                harness.runtime
                    .sources()
                    .single()
                    .sourceRevision,
            )
            harness.supervisor.ready()
            assertEquals(RuntimeCompatibility(RuntimeCompatibilityState.COMPATIBLE), harness.runtime.compatibility())
            harness.supervisor.stop()
            assertEquals(RuntimeCompatibility(RuntimeCompatibilityState.STOPPED), harness.runtime.compatibility())
            assertEquals(1, harness.packageRuntime.installedSources().size)
        }
    }

    @Test
    fun `a runner answering its handshake outside the contract is incompatible and blocks installations`() {
        val hello = JsonObject(FakeRunner.HELLO + ("version" to JsonPrimitive("not-semver")))
        harness(FakeLauncher { FakeRunner(hello = hello) }).use { harness ->
            assertEquals("RUNNER_CONTRACT_VIOLATION", assertThrows(SourceFailure::class.java) { harness.supervisor.ready() }.code)
            assertEquals(
                RuntimeCompatibility(RuntimeCompatibilityState.INCOMPATIBLE, "RUNNER_CONTRACT_VIOLATION"),
                harness.runtime.compatibility(),
            )
            assertEquals(
                "RUNNER_CONTRACT_VIOLATION",
                assertThrows(SourceFailure::class.java) { harness.packageRuntime.installedSources() }.code,
            )
        }
    }

    @Test
    fun `a runner that cannot start is unavailable, not incompatible`() {
        val launcher = FakeLauncher().also { it.failing = true }
        harness(launcher).use { harness ->
            assertEquals("RUNTIME_UNAVAILABLE", assertThrows(SourceFailure::class.java) { harness.supervisor.ready() }.code)
            assertEquals(
                RuntimeCompatibility(RuntimeCompatibilityState.UNAVAILABLE, "RUNTIME_UNAVAILABLE"),
                harness.runtime.compatibility(),
            )
            assertEquals(1, harness.packageRuntime.installedSources().size, "installations do not depend on a reachable runner")
        }
    }
}
