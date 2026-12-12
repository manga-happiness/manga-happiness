package app.mangahappiness.infrastructure.runtime.process

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.domain.models.runner.InstalledManifestVersion
import app.mangahappiness.domain.models.runner.RunnerReleaseState
import app.mangahappiness.infrastructure.runtime.client.RunnerOperations
import app.mangahappiness.infrastructure.runtime.images.ImageBufferSettings
import app.mangahappiness.infrastructure.runtime.images.ImageOperationBuffers
import app.mangahappiness.infrastructure.runtime.images.ImageOverflowStore
import app.mangahappiness.infrastructure.runtime.releases.MemoryRunnerReleaseStore
import app.mangahappiness.infrastructure.runtime.releases.ReleaseOrigin
import app.mangahappiness.infrastructure.runtime.releases.RunnerReleaseConfiguration
import app.mangahappiness.infrastructure.runtime.releases.RunnerReleaseHttp
import app.mangahappiness.infrastructure.runtime.releases.RunnerReleaseManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong

@Timeout(60)
class RunnerReleaseRollbackTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `a new release crashing before the handshake three times rolls back to the bundled runner and is rejected`() {
        val clock = AtomicLong(1_000_000)
        ReleaseOrigin().use { origin ->
            val keyFile = Files.writeString(directory.resolve("public-key.pem"), origin.publicKeyPem())
            val engines =
                Files.writeString(
                    directory.resolve("engines.json"),
                    """{"node":"26.13.0","chromium":"143.0.1","playwright":"1"}""",
                )
            val configuration =
                RunnerReleaseConfiguration(
                    ReleaseOrigin.REPOSITORY,
                    directory.resolve("releases"),
                    apiBase = URI(origin.base),
                    originHosts = setOf(origin.authority),
                    assetHosts = emptySet(),
                    publicKey = keyFile,
                    engines = engines,
                    bundledManifest = directory.resolve("missing.json"),
                    allowHttp = true,
                )
            val store = MemoryRunnerReleaseStore()
            val bundled = RunnerLaunch(listOf("/usr/local/bin/manga-runner-launcher", "/usr/bin/node", "/opt/manga/runner/main.js"), false)
            RunnerReleaseManager(
                configuration,
                store,
                bundled,
                installed = { listOf(InstalledManifestVersion("pt.toonlivre", "ToonLivre", 1)) },
                http = RunnerReleaseHttp(configuration, clock::get),
                clock = clock::get,
            ).use { manager ->
                origin.publish("1.2.0")
                manager.check()
                manager.install("1.2.0")
                val release = store.releases().single().sha256

                val launcher = FakeLauncher { FakeRunner(exitOnStart = 1) }
                val operations =
                    RunnerOperations(
                        ImageOperationBuffers(
                            ImageOverflowStore(directory.resolve("overflow")) { Long.MAX_VALUE }.also { it.prepare() },
                            { ImageBufferSettings() },
                        ),
                        ImageOverflowStore(directory.resolve("staging")) { Long.MAX_VALUE }.also { it.prepare() },
                        clock::get,
                    )
                RunnerSupervisor(
                    manager,
                    launcher,
                    directory.resolve("runtime"),
                    directory.resolve("packages"),
                    operations,
                    clock = clock::get,
                    host = mapOf("PATH" to "/bin"),
                ).use { supervisor ->
                    repeat(3) {
                        assertThrows(SourceFailure::class.java) { supervisor.ready() }
                        clock.addAndGet(Duration.ofMinutes(2).toMillis())
                    }
                    val launched = launcher.started.map { it.command.last() }
                    assertTrue(launched.all { it.contains(release) }, "the three starts used the new release")
                    assertTrue(launcher.started.all { it.environment.containsKey(RunnerEnvironment.PLAYWRIGHT_ENTRY) })

                    assertEquals(RunnerReleaseState.REJECTED, store.releases().single().state)
                    assertNull(manager.next().release)
                    assertEquals(
                        "1.2.0",
                        manager
                            .overview()
                            .rejected
                            .single()
                            .version,
                    )

                    // The next start uses the bundled runner.
                    assertThrows(SourceFailure::class.java) { supervisor.ready() }
                    assertEquals("/opt/manga/runner/main.js", launcher.last.command.last())
                }
            }
        }
    }
}
