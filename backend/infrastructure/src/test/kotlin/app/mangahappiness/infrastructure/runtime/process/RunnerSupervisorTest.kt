package app.mangahappiness.infrastructure.runtime.process

import app.mangahappiness.application.BrowserAccessFailure
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.application.models.RunnerLeaseKind
import app.mangahappiness.application.models.RuntimeCompatibilityState
import app.mangahappiness.application.models.SourceWorkState
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.proxies.NetworkRoute
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePage
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.RuntimeSourceInstallation
import app.mangahappiness.infrastructure.runtime.RuntimeSourceAdapter
import app.mangahappiness.infrastructure.runtime.channel.ProcessContract
import app.mangahappiness.infrastructure.runtime.channel.ProcessDirection
import app.mangahappiness.infrastructure.runtime.channel.ProcessRole
import app.mangahappiness.infrastructure.runtime.client.RunnerClient
import app.mangahappiness.infrastructure.runtime.client.RunnerOperations
import app.mangahappiness.infrastructure.runtime.client.RunnerRevision
import app.mangahappiness.infrastructure.runtime.client.RunnerWait
import app.mangahappiness.infrastructure.runtime.images.ImageBufferException
import app.mangahappiness.infrastructure.runtime.images.ImageBufferSettings
import app.mangahappiness.infrastructure.runtime.images.ImageOperationBuffers
import app.mangahappiness.infrastructure.runtime.images.ImageOverflowStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong

@Timeout(30)
class RunnerSupervisorTest {
    @TempDir lateinit var directory: Path

    private val clock = AtomicLong(1_000_000)
    private var settings = RunnerProcessSettings()
    private var nextNeed: Long? = null
    private val closeables = mutableListOf<AutoCloseable>()

    @AfterEach
    fun close() {
        closeables.asReversed().forEach { runCatching { it.close() } }
    }

    private inner class Stack(
        launcher: FakeLauncher,
        pageDeliverySources: () -> Set<String> = { emptySet() },
        sourceRoutes: () -> Map<String, OutboundNetworkRoute> = { emptyMap() },
    ) {
        val operations =
            RunnerOperations(
                ImageOperationBuffers(
                    ImageOverflowStore(directory.resolve("overflow")) { Long.MAX_VALUE }.also { it.prepare() },
                    { ImageBufferSettings() },
                ),
                ImageOverflowStore(directory.resolve("staging")) { Long.MAX_VALUE }.also { it.prepare() },
                clock::get,
            )
        val supervisor =
            RunnerSupervisor(
                RunnerLaunch(listOf("runner"), development = true),
                launcher,
                directory.resolve("runtime"),
                directory.resolve("packages"),
                operations,
                { nextNeed },
                settings = { settings },
                clock = clock::get,
                host = mapOf("PATH" to "/bin", "MANGA_SECRETS_KEY" to "secret", "JAVA_TOOL_OPTIONS" to "-Dx"),
                sourceRoutes = sourceRoutes,
                userAgent = "Chrome of the image",
                pageDeliverySources = pageDeliverySources,
            ).also { closeables += it }
        val client =
            RunnerClient(supervisor, operations, { sourceId, revision ->
                RunnerRevision(sourceId, revision, "a".repeat(64), 1, MANIFEST)
            })
        val runtime =
            RuntimeSourceAdapter(
                client,
                {
                    listOf(
                        RuntimeSourceInstallation(
                            SourceDescriptor("test.fake", "Fake", "en", "1.0.0", emptyMap(), "r1"),
                            "r1",
                            "a".repeat(64),
                            1,
                            1,
                            true,
                            null,
                            null,
                        ),
                    )
                },
                supervisor::compatibility,
            )
    }

    @Test
    fun `network changes send a full table to a ready runner and leave a stopped runner alone`() {
        var route = OutboundNetworkRoute.DIRECT
        val launcher = FakeLauncher()
        val stack = Stack(launcher) { mapOf("test.fake" to route) }
        stack.supervisor.networkChanged()
        assertTrue(launcher.started.isEmpty())
        stack.supervisor.ready()
        val received = launcher.last.received
        assertEquals(JsonPrimitive("welcome"), received[0]["t"])
        assertEquals(JsonPrimitive("configure-network"), received[1]["of"])
        assertTrue(received[1].getValue("routes").toString().contains("\"routeId\":\"direct\""))

        route = OutboundNetworkRoute(NetworkRoute.Via("route-v2", ProxyEndpoint("proxy.example", 3128)), null)
        stack.supervisor.networkChanged()
        val latest = launcher.last.received.last()
        assertEquals(JsonPrimitive("configure-network"), latest["of"])
        assertTrue(latest.getValue("routes").toString().contains("\"routeId\":\"route-v2\""))
    }

    @Test
    fun `the sources that accept pages of a solver reach a runner that knows them, at its start and when they change`() {
        var delivering = setOf("test.fake")

        fun settings(header: JsonObject) = header.getValue("settings") as JsonObject
        for ((level, known) in listOf("1.3" to false, "1.4" to true)) {
            delivering = setOf("test.fake")
            val hello = JsonObject(FakeRunner.HELLO + ("contract" to buildJsonArray { add(JsonPrimitive(level)) }))
            val launcher = FakeLauncher { FakeRunner(hello) }
            val stack = Stack(launcher, { delivering })
            assertNull(stack.supervisor.severalSolvers())
            stack.supervisor.ready()
            assertEquals(known, stack.supervisor.severalSolvers())
            assertEquals(known, stack.supervisor.status().severalSolvers)
            val welcome = settings(launcher.last.received.first())
            assertEquals(JsonPrimitive("Chrome of the image"), welcome["userAgent"])
            assertEquals(if (known) """["test.fake"]""" else null, welcome["pageDeliverySources"]?.toString(), level)

            delivering = emptySet()
            stack.supervisor.pageDeliveryChanged()
            waitFor { launcher.last.received.any { it["of"] == JsonPrimitive("configure") } }
            val configured = settings(launcher.last.received.last { it["of"] == JsonPrimitive("configure") })
            assertEquals(if (known) "[]" else null, configured["pageDeliverySources"]?.toString(), level)
        }
    }

    private fun advance(duration: Duration) {
        clock.addAndGet(duration.toMillis())
    }

    @Test
    fun `an operator cancels an open verification by ID when the running generation supports it`() {
        for (level in listOf("1.0", "1.1")) {
            val hello = JsonObject(FakeRunner.HELLO + ("contract" to buildJsonArray { add(JsonPrimitive(level)) }))
            val launcher = FakeLauncher { FakeRunner(hello) }
            val stack = Stack(launcher)
            val connection = stack.supervisor.ready()
            val header =
                Json.parseToJsonElement(
                    """{"t":"intervention","intervention":{"id":"verify-1","sessionId":"session-1","sourceId":"test.fake",
                   "origin":"https://fixture.invalid","reason":"CHALLENGE","generation":1,"operationIds":["search-1"],
                   "state":"WAITING_FOR_HUMAN","revision":1,"createdAt":1,"updatedAt":1,"expiresAt":2}}""",
                ) as JsonObject
            launcher.last.send(header)
            waitFor { connection.openInterventions() == 1 }
            if (level == "1.1") {
                stack.runtime.cancelIntervention("verify-1")
                waitFor { "cancel-intervention" in launcher.last.types() }
                assertEquals(JsonPrimitive("verify-1"), launcher.last.received.last()["interventionId"])
            } else {
                val failure = assertThrows(BrowserAccessFailure::class.java) { stack.runtime.cancelIntervention("verify-1") }
                assertEquals("INTERVENTION_CANCEL_UNAVAILABLE", failure.code)
                assertFalse("cancel-intervention" in launcher.last.types())
            }
        }
    }

    private fun page(id: String) =
        SourcePage(
            SourceReference(
                "test.fake",
                id,
                """{"sourceId":"test.fake","id":"$id","url":"https://fixture.invalid/$id","metadata":{},"chapterId":"c","index":0}""",
            ),
            "c",
            0,
        )

    @Test
    fun `the runner starts on demand with an explicit environment and stops after the idle period`() {
        val launcher = FakeLauncher()
        val stack = Stack(launcher)
        assertEquals(RuntimeCompatibilityState.STOPPED, stack.supervisor.compatibility().state)
        assertTrue(launcher.started.isEmpty(), "nothing starts before a need")

        val connection = stack.supervisor.ready()
        assertEquals(1L, connection.generation)
        assertEquals(RunnerSupervisorState.READY, stack.supervisor.state)
        assertEquals(RuntimeCompatibilityState.COMPATIBLE, stack.supervisor.compatibility().state)
        val welcome = launcher.last.received.first()
        assertEquals(JsonPrimitive("welcome"), welcome["t"])
        assertEquals(JsonPrimitive("1.0"), welcome["level"])
        val environment = launcher.last.environment
        assertFalse("MANGA_SECRETS_KEY" in environment)
        assertFalse("JAVA_TOOL_OPTIONS" in environment)
        assertEquals(RunnerEnvironment.NODE_OPTIONS, environment["NODE_OPTIONS"])
        assertEquals(
            directory
                .resolve("runtime")
                .toAbsolutePath()
                .normalize()
                .toString(),
            environment["MANGA_RUNTIME_DIRECTORY"],
        )

        advance(Duration.ofMinutes(9))
        stack.supervisor.tick()
        assertEquals(RunnerSupervisorState.READY, stack.supervisor.state)
        advance(Duration.ofMinutes(2))
        stack.supervisor.tick()
        assertEquals(RunnerSupervisorState.STOPPED, stack.supervisor.state)
        assertEquals(RuntimeCompatibilityState.STOPPED, stack.supervisor.compatibility().state)
        assertFalse(launcher.last.isAlive)

        assertEquals(2L, stack.supervisor.ready().generation)
        assertEquals(2, launcher.started.size)
    }

    @Test
    fun `a scheduled need inside the idle period, a lease or a zero period keep the runner up`() {
        val launcher = FakeLauncher()
        val stack = Stack(launcher)
        stack.supervisor.ready()

        nextNeed = clock.get() + Duration.ofMinutes(15).toMillis()
        advance(Duration.ofMinutes(11))
        stack.supervisor.tick()
        assertEquals(RunnerSupervisorState.READY, stack.supervisor.state, "the chapter check is due within the period")

        stack.supervisor.hold(RunnerLeaseKind.READING, "reading-1", clock.get() + Duration.ofMinutes(30).toMillis())
        nextNeed = null
        advance(Duration.ofMinutes(20))
        stack.supervisor.tick()
        assertEquals(RunnerSupervisorState.READY, stack.supervisor.state, "a live reading holds the runner")

        settings = RunnerProcessSettings(idlePeriod = Duration.ZERO)
        advance(Duration.ofMinutes(60))
        stack.supervisor.tick()
        assertEquals(RunnerSupervisorState.READY, stack.supervisor.state, "the reading expired but idle stop is disabled")

        settings = RunnerProcessSettings()
        nextNeed = clock.get() + Duration.ofHours(2).toMillis()
        advance(Duration.ofMinutes(11))
        stack.supervisor.tick()
        assertEquals(RunnerSupervisorState.STOPPED, stack.supervisor.state, "the next check is far away")
    }

    @Test
    fun `a stored chapter thumbnail never reaches a runner on an earlier level`() {
        val hello = JsonObject(FakeRunner.HELLO + ("contract" to buildJsonArray { add(JsonPrimitive("1.1")) }))
        val launcher = FakeLauncher { FakeRunner(hello) }
        val stack = Stack(launcher)
        val reference =
            SourceReference(
                "test.fake",
                "c1",
                """{"sourceId":"test.fake","id":"c1","url":"https://fixture.invalid/c1","metadata":{"thumbnailUrl":"kept"},""" +
                    """"mangaId":"m1","name":"1","thumbnailUrl":"https://fixture.invalid/c1.jpg"}""",
                "https://fixture.invalid/c1",
            )
        val chapter = Chapter(reference, "m1", "1")
        stack.runtime.beginPages(chapter, "pages-1", "r1")
        waitFor { launcher.last.submitted().isNotEmpty() }
        val sent =
            launcher.last
                .submitted()
                .single()
                .getValue("input") as JsonObject
        val sentChapter = sent.getValue("chapter") as JsonObject
        assertFalse("thumbnailUrl" in sentChapter, "level 1.1 declares no chapter thumbnail")
        // Source metadata is opaque: a key of the same name inside it is the source's own.
        assertEquals(JsonPrimitive("kept"), (sentChapter.getValue("metadata") as JsonObject)["thumbnailUrl"])
        assertTrue(
            ProcessContract.bundled
                .validate(
                    "1.1",
                    ProcessRole.RUNNER,
                    ProcessDirection.DOWN,
                    launcher.last.submitted().single(),
                ).isEmpty(),
        )

        val refused =
            assertThrows(SourceFailure::class.java) {
                stack.client.submit(
                    "thumbnail-1",
                    "test.fake",
                    "r1",
                    "getChapterThumbnail",
                    buildJsonObject { put("chapter", Json.parseToJsonElement(reference.json)) },
                    RunnerWait.INTERACTIVE,
                )
            }
        assertEquals(RunnerClient.METHOD_UNAVAILABLE, refused.code)
        assertEquals(1, launcher.last.submitted().size)
    }

    @Test
    fun `the watchdog kills a silent runner with operations and fails them as retryable`() {
        val launcher = FakeLauncher()
        val stack = Stack(launcher)
        val work = stack.runtime.beginReaderImage(page("p1"), "reader-1", "r1")
        assertEquals(SourceWorkState.RUNNING, work.state)
        stack.client.await("reader-1", Duration.ofSeconds(5)) { true }

        advance(Duration.ofSeconds(10))
        stack.supervisor.tick()
        assertEquals(RunnerSupervisorState.READY, stack.supervisor.state, "two missed periods are tolerated")
        advance(Duration.ofSeconds(10))
        stack.supervisor.tick()

        waitFor { stack.supervisor.state == RunnerSupervisorState.BACKOFF }
        assertEquals("WATCHDOG", stack.supervisor.lastEnd)
        val failed = stack.runtime.work("reader-1")
        assertEquals(SourceWorkState.FAILED, failed.state)
        assertEquals("RUNTIME_UNAVAILABLE", failed.errorCode)
        assertTrue(failed.retryable)
        assertFalse(launcher.last.isAlive)

        // A silent but idle runner is not killed.
        advance(Duration.ofMinutes(2))
        stack.supervisor.ready()
        advance(Duration.ofMinutes(1))
        stack.supervisor.tick()
        assertEquals(RunnerSupervisorState.READY, stack.supervisor.state)
    }

    @Test
    fun `a crash during a download and an online reading fails both as retryable and the next need restarts`() {
        val launcher =
            FakeLauncher {
                FakeRunner(onSubmit = { runner, command ->
                    // Both images start streaming, and the runner dies before finishing either.
                    runner.stream(command, ByteArray(32) { 7 }, end = false)
                })
            }
        val stack = Stack(launcher)
        val download = stack.runtime.beginImage(page("p1"), "download-1", "session-1", 1, "r1")
        val reading = stack.runtime.beginReaderImage(page("p2"), "reader-1", "r1")
        stack.client.await("download-1", Duration.ofSeconds(5)) { it["state"] == JsonPrimitive("STREAMING") }
        stack.client.await("reader-1", Duration.ofSeconds(5)) { it["state"] == JsonPrimitive("STREAMING") }
        // The snapshot taken at submission may already see the first chunk on a slow machine.
        val inFlight = setOf(SourceWorkState.RUNNING, SourceWorkState.IMAGE_READY)
        assertTrue(download.state in inFlight, "download: ${download.state}")
        assertTrue(reading.state in inFlight, "reading: ${reading.state}")
        assertEquals(SourceWorkState.IMAGE_READY, stack.runtime.work("reader-1").state)
        val image = stack.runtime.image("reader-1")
        val first = ByteArray(32)
        assertEquals(32, image.input.readNBytes(first, 0, 32))
        assertArrayEquals(ByteArray(32) { 7 }, first)

        launcher.last.exit()
        waitFor { stack.supervisor.state == RunnerSupervisorState.BACKOFF }

        // The reading's stream fails instead of hanging, and the operation is retryable.
        val broken = assertThrows(ImageBufferException::class.java) { image.input.read() }
        assertEquals("RUNTIME_UNAVAILABLE", broken.code)
        for (id in listOf("download-1", "reader-1")) {
            val work = stack.runtime.work(id)
            assertEquals(SourceWorkState.FAILED, work.state, id)
            assertEquals("RUNTIME_UNAVAILABLE", work.errorCode, id)
            assertTrue(work.retryable, id)
        }
        // The download's partial bytes are never handed out.
        val partial = assertThrows(SourceFailure::class.java) { stack.runtime.image("download-1") }
        assertEquals("RUNTIME_UNAVAILABLE", partial.code)
        assertTrue(partial.retryable)
        assertEquals(RunnerSupervisorState.BACKOFF, stack.supervisor.state)
        assertEquals(RuntimeCompatibilityState.UNAVAILABLE, stack.supervisor.compatibility().state)

        // While the backoff lasts the queue keeps its retry; afterwards a new generation starts clean.
        assertEquals("RUNTIME_UNAVAILABLE", assertThrows(SourceFailure::class.java) { stack.supervisor.ready() }.code)
        advance(Duration.ofSeconds(2))
        val retried = stack.runtime.beginImage(page("p1"), "download-2", "session-1", 1, "r1")
        assertTrue(retried.state in inFlight, "retried: ${retried.state}")
        assertEquals(2, launcher.started.size)
        assertEquals(2L, stack.operations.generation("download-2"))
        // Each generation loads the revision again before its first operation.
        assertEquals(
            listOf("configure-network", "load-revision"),
            launcher.last.received
                .filter {
                    it["t"] == JsonPrimitive("request")
                }.map { (it["of"] as JsonPrimitive).content },
        )
    }

    @Test
    fun `a completed download image stays readable after the generation ends`() {
        val launcher = FakeLauncher { FakeRunner(onSubmit = { runner, command -> runner.stream(command, ByteArray(100) { 3 }) }) }
        val stack = Stack(launcher)
        stack.runtime.beginImage(page("p1"), "download-1", null, null, "r1")
        stack.client.await("download-1", Duration.ofSeconds(5)) { it["state"] == JsonPrimitive("STREAMED") }
        assertEquals(SourceWorkState.IMAGE_READY, stack.runtime.work("download-1").state)
        launcher.last.exit()
        stack.runtime.image("download-1").use { assertArrayEquals(ByteArray(100) { 3 }, it.input.readAllBytes()) }
        assertEquals(
            "STREAM_NOT_REPLAYABLE",
            assertThrows(SourceFailure::class.java) { stack.runtime.image("download-1") }.code,
        )
    }

    @Test
    fun `an idle runner above its memory limit is recycled, a busy one is not`() {
        val launcher = FakeLauncher()
        val stack = Stack(launcher)
        settings = RunnerProcessSettings(recycleRssBytes = 1000)
        stack.runtime.beginReaderImage(page("p1"), "reader-1", "r1")
        stack.client.await("reader-1", Duration.ofSeconds(5)) { true }
        launcher.last.rss = 5000
        launcher.last.heartbeat(1)
        waitFor { stack.supervisor.current()?.residentBytes() == 5000L }
        stack.supervisor.tick()
        assertEquals(RunnerSupervisorState.READY, stack.supervisor.state, "operations are never interrupted by the limit")

        stack.runtime.cancel("reader-1")
        waitFor { launcher.last.received.any { it["t"] == JsonPrimitive("cancel") } }
        launcher.last.operation(stack.client.operation("reader-1")!!.toCommand(), "CANCELLED")
        waitFor { stack.operations.active(1) == 0 }
        stack.supervisor.tick()
        assertEquals(RunnerSupervisorState.STOPPED, stack.supervisor.state)
        assertEquals("RECYCLED", stack.supervisor.lastEnd)
    }

    @Test
    fun `a runner that cannot start is unavailable and backs off, a runner outside the contract is incompatible`() {
        val launcher = FakeLauncher()
        launcher.failing = true
        val stack = Stack(launcher)
        val failure = assertThrows(SourceFailure::class.java) { stack.supervisor.ready() }
        assertEquals("RUNTIME_UNAVAILABLE", failure.code)
        assertTrue(failure.retryable)
        assertEquals(RuntimeCompatibilityState.UNAVAILABLE, stack.supervisor.compatibility().state)
        launcher.failing = false
        assertThrows(SourceFailure::class.java) { stack.supervisor.ready() }
        assertTrue(launcher.started.isEmpty(), "no start while the backoff lasts")
        advance(Duration.ofSeconds(1))
        stack.supervisor.ready()
        assertEquals(RuntimeCompatibilityState.COMPATIBLE, stack.supervisor.compatibility().state)

        val other =
            Stack(
                FakeLauncher {
                    FakeRunner(
                        hello =
                            buildJsonObject {
                                put("t", "hello")
                                put("role", "runner")
                                put("version", "9.0.0")
                                put(
                                    "contract",
                                    buildJsonArray {
                                        add(JsonPrimitive("0.8"))
                                        add(JsonPrimitive("0.9"))
                                    },
                                )
                                put("manifestVersions", buildJsonArray { add(JsonPrimitive(1)) })
                            },
                    )
                },
            )
        val incompatible = assertThrows(SourceFailure::class.java) { other.supervisor.ready() }
        assertEquals("INCOMPATIBLE_VERSION", incompatible.code)
        assertFalse(incompatible.retryable)
        assertEquals(RuntimeCompatibilityState.INCOMPATIBLE, other.supervisor.compatibility().state)
        assertEquals("INCOMPATIBLE_VERSION", other.supervisor.compatibility().code)
        assertEquals("INCOMPATIBLE_VERSION", other.supervisor.incompatibility())
    }

    @Test
    fun `the startup check waits out backoffs, stops early on isolation and fails after its attempts`() {
        val recovering = FakeLauncher()
        recovering.failing = true
        val starting = Stack(recovering)
        var waits = 0
        starting.supervisor.verifyStartup(sleep = {
            waits++
            recovering.failing = false
            advance(Duration.ofMillis(it))
        })
        assertEquals(1, waits)
        assertEquals(RuntimeCompatibilityState.COMPATIBLE, starting.supervisor.compatibility().state)

        val isolated = FakeLauncher { FakeRunner(exitOnStart = RunnerIsolation.EXIT_CODE) }
        val refused = Stack(isolated)
        val isolation =
            assertThrows(SourceFailure::class.java) { refused.supervisor.verifyStartup(sleep = { advance(Duration.ofMillis(it)) }) }
        assertEquals(RunnerIsolation.CODE, isolation.code)
        assertEquals(1, isolated.started.size)

        val broken = FakeLauncher()
        broken.failing = true
        val unavailable = Stack(broken)
        val failure =
            assertThrows(SourceFailure::class.java) {
                unavailable.supervisor.verifyStartup(attempts = 3, sleep = { advance(Duration.ofMillis(it)) })
            }
        assertEquals("RUNTIME_UNAVAILABLE", failure.code)
    }

    @Test
    fun `a launcher refused by no-new-privileges reports isolation as unavailable and backs off`() {
        val launcher = FakeLauncher { FakeRunner(exitOnStart = RunnerIsolation.EXIT_CODE) }
        val stack = Stack(launcher)
        val failure = assertThrows(SourceFailure::class.java) { stack.supervisor.ready() }
        assertEquals(RunnerIsolation.CODE, failure.code)
        assertEquals(RuntimeCompatibilityState.UNAVAILABLE, stack.supervisor.compatibility().state)
        assertEquals(RunnerIsolation.CODE, stack.supervisor.compatibility().code)
        assertNull(stack.supervisor.incompatibility())
        // The backoff holds: no new start until it passes.
        assertEquals(RunnerIsolation.CODE, assertThrows(SourceFailure::class.java) { stack.supervisor.ready() }.code)
        assertEquals(1, launcher.started.size)
        advance(Duration.ofSeconds(2))
        assertEquals(RunnerIsolation.CODE, assertThrows(SourceFailure::class.java) { stack.supervisor.ready() }.code)
        assertEquals(2, launcher.started.size)
    }

    @Test
    fun `a restart ends the generation in order and the next need starts a new one`() {
        val launcher = FakeLauncher()
        val stack = Stack(launcher)
        stack.runtime.beginReaderImage(page("p1"), "reader-1", "r1")
        stack.client.await("reader-1", Duration.ofSeconds(5)) { true }
        stack.supervisor.restart()
        assertEquals(RunnerSupervisorState.STOPPED, stack.supervisor.state)
        assertEquals("RUNTIME_UNAVAILABLE", stack.runtime.work("reader-1").errorCode)
        assertEquals(2L, stack.supervisor.ready().generation)
        assertNull(stack.operations.generation("unknown"))
        assertNotNull(stack.supervisor.current())
    }

    private fun JsonObject.toCommand(): JsonObject =
        buildJsonObject {
            put("operationId", this@toCommand["operationId"]!!)
            put("sourceId", this@toCommand["sourceId"]!!)
            put("sourceRevision", this@toCommand["sourceRevision"]!!)
            put("method", this@toCommand["method"]!!)
        }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "condition not reached" }
            Thread.sleep(10)
        }
    }

    private companion object {
        val MANIFEST =
            buildJsonObject {
                put("manifestVersion", 1)
                put("entrypoint", "index.mjs")
                put("id", "test.fake")
                put("name", "Fake")
                put("language", "en")
                put("version", "1.0.0")
                put("capabilities", FakeRunner.CAPABILITIES)
            }
    }
}
