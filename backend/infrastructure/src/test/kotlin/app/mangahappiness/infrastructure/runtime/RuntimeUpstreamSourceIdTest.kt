package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.models.UpstreamWorkInput
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.lifecycle.RuntimeSourceInstallation
import app.mangahappiness.infrastructure.json.JsonValues.obj
import app.mangahappiness.infrastructure.json.JsonValues.text
import app.mangahappiness.infrastructure.runtime.client.RunnerClient
import app.mangahappiness.infrastructure.runtime.client.RunnerOperations
import app.mangahappiness.infrastructure.runtime.client.RunnerRevision
import app.mangahappiness.infrastructure.runtime.images.ImageBufferSettings
import app.mangahappiness.infrastructure.runtime.images.ImageOperationBuffers
import app.mangahappiness.infrastructure.runtime.images.ImageOverflowStore
import app.mangahappiness.infrastructure.runtime.process.FakeLauncher
import app.mangahappiness.infrastructure.runtime.process.FakeRunner
import app.mangahappiness.infrastructure.runtime.process.RunnerLaunch
import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisor
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration

/** The backup's upstream source ID and accepted IDs reach the runner at contract level 1.0. */
@Timeout(15)
class RuntimeUpstreamSourceIdTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `level 4_2 sends the backup ID in toLocal and loads a manifest with accepted IDs`() {
        withRunner(listOf("1.0"), accepting = true) { runtime, runner ->
            runtime.toLocal("test.identity", "offline", listOf(UpstreamWorkInput("w1", "/manga/1")), "identity-1", "2254206691424219256")
            runtime.toLocal("test.identity", "offline", listOf(UpstreamWorkInput("w2", "/manga/2")), "identity-2")
            val (withId, withoutId) = runner().submitted().map { checkNotNull(it.obj("input")) }
            assertEquals("2254206691424219256", withId.text("upstreamSourceId"))
            assertFalse("upstreamSourceId" in withoutId)
            val load = runner().received.single { it.text("of") == "load-revision" }
            assertTrue("acceptedUpstreamSourceIds" in checkNotNull(load.obj("manifest")))
        }
    }

    private fun withRunner(
        levels: List<String>,
        accepting: Boolean,
        test: (RuntimeSourceAdapter, () -> FakeRunner) -> Unit,
    ) {
        val hello =
            buildJsonObject {
                put("t", "hello")
                put("role", "runner")
                put("version", "1.0.0")
                putJsonArray("contract") { levels.forEach { add(it) } }
                putJsonArray("manifestVersions") { add(1) }
            }
        val launcher = FakeLauncher { FakeRunner(hello = hello, onSubmit = ::answer) }
        val operations =
            RunnerOperations(
                ImageOperationBuffers(ImageOverflowStore(directory.resolve("overflow")) { Long.MAX_VALUE }.also { it.prepare() }, {
                    ImageBufferSettings()
                }),
                ImageOverflowStore(directory.resolve("staging")) { Long.MAX_VALUE }.also { it.prepare() },
            )
        RunnerSupervisor(
            RunnerLaunch(listOf("runner"), development = true),
            launcher,
            directory.resolve("runtime"),
            directory.resolve("packages"),
            operations,
            userAgent = { RunnerHarness.USER_AGENT },
        ).use { supervisor ->
            val manifest =
                buildJsonObject {
                    put("manifestVersion", 1)
                    put("entrypoint", "index.mjs")
                    put("id", "test.identity")
                    put("name", "Identity")
                    put("language", "pt-br")
                    put("version", "1.0.0")
                    put("capabilities", JsonObject(FakeRunner.CAPABILITIES + ("upstreamIdentity" to JsonPrimitive("offline"))))
                    if (accepting) putJsonArray("acceptedUpstreamSourceIds") { add("784276282691018699") }
                }
            val client =
                RunnerClient(
                    supervisor,
                    operations,
                    { sourceId, revision -> RunnerRevision(sourceId, revision, "c".repeat(64), 1, manifest) },
                )
            val installed =
                RuntimeSourceInstallation(
                    SourceDescriptor("test.identity", "Identity", "pt-br", "1.0.0", emptyMap(), "r1", upstreamIdentity = "offline"),
                    "r1",
                    "c".repeat(64),
                    1,
                    1,
                    true,
                    null,
                    null,
                )
            test(RuntimeSourceAdapter(client, { listOf(installed) }, supervisor::compatibility, Duration.ofSeconds(5))) { launcher.last }
        }
    }

    private fun answer(
        runner: FakeRunner,
        command: JsonObject,
    ) {
        runner.operation(
            command,
            "SUCCEEDED",
            mapOf(
                "result" to
                    buildJsonObject {
                        put("direction", "toLocal")
                        putJsonArray("works") {}
                    },
            ),
        )
    }
}
