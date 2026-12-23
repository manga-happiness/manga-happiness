package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.models.RuntimeChallengeSolver
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePage
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.RuntimeSourceInstallation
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

@Timeout(15)
class RuntimeWaitClassTest {
    @TempDir lateinit var directory: Path

    /** Final state answered for each method; unknown methods succeed immediately. */
    private val states = ConcurrentHashMap<String, String>()

    @Test
    fun `interactive discovery and background downloads declare their wait class`() {
        withRunner(Duration.ofSeconds(5)) { runtime, runner ->
            runtime.search("test.wait", 1, "query", emptyMap())
            val chapter =
                SourceReference(
                    "test.wait",
                    "chapter",
                    """{"sourceId":"test.wait","id":"chapter","url":"https://fixture.invalid/1","metadata":{},""" +
                        """"mangaId":"manga","name":"1"}""",
                )
            val page =
                SourceReference(
                    "test.wait",
                    "page",
                    """{"sourceId":"test.wait","id":"page","url":"https://fixture.invalid/1","metadata":{},""" +
                        """"chapterId":"chapter","index":0}""",
                )
            runtime.beginPages(Chapter(chapter, "manga", "1"), "pages-op", null)
            runtime.beginImage(SourcePage(page, "chapter", 0), "image-op", null, null, null)
            runtime.beginReaderImage(SourcePage(page, "chapter", 0), "reader-op", "r1")
            val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
            while (runner().submitted().size < 4) {
                check(System.nanoTime() < deadline)
                Thread.sleep(10)
            }
            val byMethod = runner().submitted().groupBy { it.text("method") }
            val search = byMethod.getValue("getSearchManga").single()
            assertEquals("interactive", search.text("wait"))
            assertEquals(5000, search.getValue("timeoutMs").jsonPrimitive.int)
            assertEquals("r1", search.text("sourceRevision"))
            assertEquals("background", byMethod.getValue("getPageList").single().text("wait"))
            assertEquals(listOf("background", "interactive"), byMethod.getValue("getImage").map { it.text("wait") })
        }
    }

    @Test
    fun `an interactive operation past its deadline is cancelled in the runner`() {
        states["getSearchManga"] = "RUNNING"
        withRunner(Duration.ofMillis(300)) { runtime, runner ->
            val failure = assertThrows(SourceFailure::class.java) { runtime.search("test.wait", 1, "slow", emptyMap(), "late-op") }
            assertEquals("TIMEOUT", failure.code)
            assertTrue(failure.retryable)
            val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
            while (runner().received.none { it["t"] == JsonPrimitive("cancel") }) {
                check(System.nanoTime() < deadline)
                Thread.sleep(10)
            }
            assertEquals("late-op", runner().received.single { it["t"] == JsonPrimitive("cancel") }.text("op"))
        }
    }

    @Test
    fun `a solver queue timeout reaches the application as a retryable typed failure`() {
        states["getSearchManga"] = "EXPIRED"
        withRunner(Duration.ofSeconds(5)) { runtime, _ ->
            val failure = assertThrows(SourceFailure::class.java) { runtime.search("test.wait", 1, "busy", emptyMap()) }
            assertEquals("CHALLENGE_SOLVER_TIMEOUT", failure.code)
            assertTrue(failure.retryable)
        }
    }

    @Test
    fun `an HTTP failure brings its status with the operation and not as the status of the request`() {
        states["getSearchManga"] = "FAILED"
        withRunner(Duration.ofSeconds(5)) { runtime, _ ->
            val failure = assertThrows(SourceFailure::class.java) { runtime.search("test.wait", 1, "gone", emptyMap()) }
            assertEquals("HTTP_ERROR", failure.code)
            assertEquals(404, failure.work?.httpStatus)
            // The API forwards this one, and the interface explains it with texts about repositories.
            assertNull(failure.httpStatus)
        }
    }

    @Test
    fun `the challenge solver limit stays on the Kotlin side and never reaches the runner`() {
        withRunner(Duration.ofSeconds(5)) { runtime, runner ->
            assertEquals(RuntimeChallengeSolver(1, false), runtime.challengeSolver())
            assertEquals(RuntimeChallengeSolver(4, true), runtime.configureChallengeSolver(4))
            assertEquals(RuntimeChallengeSolver(4, true), runtime.challengeSolver())
            runtime.search("test.wait", 1, "query", emptyMap())
            assertTrue(runner().received.none { it["t"] == JsonPrimitive("request") && it.text("of") == "configure" })
        }
    }

    private fun withRunner(
        timeout: Duration,
        test: (RuntimeSourceAdapter, () -> FakeRunner) -> Unit,
    ) {
        val launcher = FakeLauncher { FakeRunner(onSubmit = ::answer) }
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
                    put("id", "test.wait")
                    put("name", "Wait")
                    put("language", "en")
                    put("version", "1.0.0")
                    put("capabilities", FakeRunner.CAPABILITIES)
                }
            val client =
                RunnerClient(
                    supervisor,
                    operations,
                    { sourceId, revision -> RunnerRevision(sourceId, revision, "b".repeat(64), 1, manifest) },
                )
            val installed =
                RuntimeSourceInstallation(
                    SourceDescriptor("test.wait", "Wait", "en", "1.0.0", emptyMap(), "r1"),
                    "r1",
                    "b".repeat(64),
                    1,
                    1,
                    true,
                    null,
                    null,
                )
            test(RuntimeSourceAdapter(client, { listOf(installed) }, supervisor::compatibility, timeout)) { launcher.last }
        }
    }

    private fun answer(
        runner: FakeRunner,
        command: JsonObject,
    ) {
        val method = command.text("method")!!
        val state = states[method] ?: "SUCCEEDED"
        val extra = mutableMapOf<String, JsonElement>()
        if (state == "EXPIRED") {
            extra["error"] =
                buildJsonObject {
                    put("code", "CHALLENGE_SOLVER_TIMEOUT")
                    put("message", "Timed out")
                    put("retryable", true)
                }
        }
        if (state == "FAILED") {
            extra["error"] =
                buildJsonObject {
                    put("code", "HTTP_ERROR")
                    put("message", "Source operation failed")
                    put("retryable", false)
                    put("httpStatus", 404)
                }
        }
        if (state == "SUCCEEDED") {
            extra["result"] =
                when (method) {
                    "getSearchManga" -> {
                        buildJsonObject {
                            putJsonArray("items") {}
                            put("page", 1)
                            put("hasNextPage", false)
                        }
                    }

                    else -> {
                        buildJsonObject {}
                    }
                }
        }
        runner.operation(command, if (method == "getImage") "RUNNING" else state, extra.takeIf { method != "getImage" }.orEmpty())
    }
}
