package app.mangahappiness.infrastructure.runtime.solver

import app.mangahappiness.infrastructure.runtime.channel.ProcessContract
import app.mangahappiness.infrastructure.runtime.channel.ProcessDirection
import app.mangahappiness.infrastructure.runtime.channel.ProcessMessage
import app.mangahappiness.infrastructure.runtime.channel.ProcessRole
import app.mangahappiness.infrastructure.runtime.process.RunnerIsolation
import app.mangahappiness.infrastructure.runtime.process.RunnerLaunch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/** The scenarios of the `challenge-solver-queue` spec, with fake solver processes. */
@Timeout(30)
class ProcessSolverBridgeTest {
    @TempDir lateinit var directory: Path

    private val clock = AtomicLong(1_000_000)
    private var settings = SolverProcessSettings(flareSolverrUrl = "http://127.0.0.1:8191", idlePeriod = Duration.ofMinutes(5))
    private val closeables = mutableListOf<AutoCloseable>()

    /** Everything the bridge answered to the runner, validated against the runner contract. */
    private val toRunner = CopyOnWriteArrayList<JsonObject>()

    @AfterEach
    fun close() {
        closeables.asReversed().forEach { runCatching { it.close() } }
    }

    private fun bridge(
        launcher: FakeSolverLauncher = FakeSolverLauncher(),
        limit: Int = 1,
    ) = ProcessSolverBridge(
        RunnerLaunch(listOf("runner"), development = true),
        launcher,
        directory.resolve("runtime"),
        settings = { settings },
        clock = clock::get,
        host = mapOf("PATH" to "/bin", "MANGA_SECRETS_KEY" to "secret", "PLAYWRIGHT_BROWSERS_PATH" to "/opt/browsers"),
        initialLimit = limit,
    ).also { closeables += it }

    private fun reply(header: JsonObject) {
        // Automatic browsers exist from level 1.2; every earlier answer is valid there too.
        val violations = ProcessContract.bundled.validate("1.2", ProcessRole.RUNNER, ProcessDirection.DOWN, header)
        check(violations.isEmpty()) { "Bridge answered the runner outside the contract: $violations" }
        toRunner += header
    }

    private fun ProcessSolverBridge.receive(
        header: JsonObject,
        generation: Long = 1,
    ) = onMessage(generation, ProcessMessage((header["t"] as JsonPrimitive).content, header, null), ::reply)

    private fun need(
        request: String,
        sourceId: String = "source.a",
        wait: String = "background",
        deadline: Long? = null,
    ) = buildJsonObject {
        put("t", "need-solver")
        put("request", request)
        put("sourceId", sourceId)
        put("sessionId", "session-$sourceId")
        put("sessionGeneration", 1)
        put("interventionId", "intervention-$request")
        put("url", "https://fixture.invalid/$request")
        putJsonObject("identity") {
            put("userAgent", "UA")
            put("policy", "fixed")
        }
        put("wait", wait)
        deadline?.let { put("deadline", it) }
        put("seed", "b".repeat(32))
    }

    private fun openBrowser(
        browser: String,
        intervention: String = "intervention-1",
        generation: Long = 1,
    ) = buildJsonObject {
        put("t", "open-browser")
        put("browser", browser)
        put("sourceId", "source.a")
        put("sessionId", "session-1")
        put("sessionGeneration", generation)
        put("interventionId", intervention)
        put("url", "https://fixture.invalid/page")
        putJsonObject("identity") {
            put("userAgent", "UA")
            put("policy", "fixed")
        }
        put("human", true)
        put("timeoutMs", 60_000)
    }

    /** The browser of an automatic task (level 1.2): no intervention, waiting by its operation's class. */
    private fun automaticBrowser(
        browser: String,
        wait: String = "background",
        deadline: Long? = null,
    ) = buildJsonObject {
        put("t", "open-browser")
        put("browser", browser)
        put("sourceId", "source.b")
        put("sessionId", "session-b")
        put("sessionGeneration", 1)
        put("url", "https://fixture.invalid/robots.txt")
        putJsonObject("identity") {
            put("userAgent", "UA")
            put("policy", "fixed")
        }
        put("human", false)
        put("timeoutMs", 30_000)
        put("wait", wait)
        deadline?.let { put("deadline", it) }
    }

    private fun solves(launcher: FakeSolverLauncher) = launcher.started.flatMap { it.requests("solve") }

    private fun answers(type: String) = toRunner.filter { it["t"] == JsonPrimitive(type) }

    @Test
    fun `an unconfigured automatic solver never takes a slot or starts a process`() {
        settings = settings.copy(flareSolverrUrl = null)
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher)
        bridge.receive(need("no-solver"))
        assertEquals(0, bridge.waiting())
        assertTrue(launcher.started.isEmpty())
        eventually { answers("solver-failed").size == 1 }
        val error = answers("solver-failed").single()["error"] as JsonObject
        assertEquals(JsonPrimitive("CHALLENGE_SOLVER_UNAVAILABLE"), error["code"])
    }

    private fun rid(request: JsonObject) = (request["rid"] as JsonPrimitive).longOrNull!!

    private fun solverOf(
        launcher: FakeSolverLauncher,
        url: String,
    ): Pair<FakeSolver, Long> {
        val solver = launcher.started.first { s -> s.requests("solve").any { it["url"] == JsonPrimitive(url) } }
        return solver to rid(solver.requests("solve").first { it["url"] == JsonPrimitive(url) })
    }

    private fun eventually(
        timeout: Duration = Duration.ofSeconds(10),
        condition: () -> Boolean,
    ) {
        val end = System.nanoTime() + timeout.toNanos()
        while (!condition()) {
            check(System.nanoTime() < end) { "Condition not reached in time" }
            Thread.sleep(10)
        }
    }

    /** Waits a little and checks that [condition] stays true. */
    private fun stays(condition: () -> Boolean) {
        repeat(20) {
            assertTrue(condition())
            Thread.sleep(10)
        }
    }

    @Test
    fun `two sources share the default limit of one`() {
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher)
        bridge.receive(need("r1", "source.a"))
        bridge.receive(need("r2", "source.b"))
        eventually { solves(launcher).size == 1 }
        stays { solves(launcher).size == 1 && bridge.waiting() == 1 }
        val (solver, rid) = solverOf(launcher, "https://fixture.invalid/r1")
        solver.refuse(rid)
        eventually { solves(launcher).size == 2 }
        eventually { answers("solver-failed").size == 1 }
        assertEquals(JsonPrimitive("r1"), answers("solver-failed").single()["request"])
        // The idle solver process is reused for the next grant.
        assertEquals(1, launcher.started.size)
        val (same, second) = solverOf(launcher, "https://fixture.invalid/r2")
        same.grant(second)
        eventually { answers("solver-granted").size == 1 }
        val granted = answers("solver-granted").single()
        assertEquals(JsonPrimitive("r2"), granted["request"])
        assertEquals(JsonPrimitive("a".repeat(32)), granted["delivery"])
        // Whether FlareSolverr met a challenge reaches the runner unchanged.
        assertEquals(JsonPrimitive(false), granted["challenge"])
        // The seed passes untouched; the environment is the explicit list plus the browser path.
        assertEquals(JsonPrimitive("b".repeat(32)), solves(launcher).last()["seed"])
        assertEquals(listOf("runner", "solver"), launcher.started.single().command)
        assertFalse("MANGA_SECRETS_KEY" in launcher.started.single().environment)
        assertEquals("/opt/browsers", launcher.started.single().environment["PLAYWRIGHT_BROWSERS_PATH"])
    }

    @Test
    fun `a limit of three runs three resolutions and the fourth waits`() {
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher, limit = 3)
        (1..4).forEach { bridge.receive(need("r$it", "source.$it")) }
        eventually { solves(launcher).size == 3 }
        stays { solves(launcher).size == 3 && bridge.waiting() == 1 && bridge.busy() == 3 }
        assertEquals(3, launcher.started.size)
        val (solver, rid) = solverOf(launcher, "https://fixture.invalid/r1")
        solver.grant(rid)
        eventually { solves(launcher).size == 4 }
        assertEquals(3, launcher.started.size, "the freed solver process takes the fourth")
    }

    @Test
    fun `operations without a challenge neither take nor wait for a slot`() {
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher)
        bridge.tick()
        assertEquals(0, bridge.busy())
        assertEquals(0, bridge.waiting())
        assertTrue(launcher.started.isEmpty(), "no solver process starts without a need")
    }

    @Test
    fun `an interactive wait expiring in the queue fails retryably without calling the solver`() {
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher)
        bridge.receive(need("r1"))
        eventually { solves(launcher).size == 1 }
        bridge.receive(need("search", "source.b", wait = "interactive", deadline = clock.get() + 5_000))
        clock.addAndGet(6_000)
        bridge.tick()
        eventually { answers("solver-failed").isNotEmpty() }
        val failed = answers("solver-failed").single()
        assertEquals(JsonPrimitive("search"), failed["request"])
        val error = failed["error"] as JsonObject
        assertEquals(JsonPrimitive(SolverFailure.TIMEOUT), error["code"])
        assertEquals(true, (error["retryable"] as JsonPrimitive).booleanOrNull)
        assertEquals(0, bridge.waiting())
        val (solver, rid) = solverOf(launcher, "https://fixture.invalid/r1")
        solver.grant(rid)
        stays { solves(launcher).size == 1 }
    }

    @Test
    fun `a granted interactive resolution uses at most the remaining time`() {
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher)
        bridge.receive(need("r1"))
        eventually { solves(launcher).size == 1 }
        bridge.receive(need("search", "source.b", wait = "interactive", deadline = clock.get() + 20_000))
        clock.addAndGet(8_000)
        val (solver, rid) = solverOf(launcher, "https://fixture.invalid/r1")
        solver.grant(rid)
        eventually { solves(launcher).size == 2 }
        val timeout = (solves(launcher).last()["timeoutMs"] as JsonPrimitive).longOrNull!!
        assertTrue(timeout <= 12_000, "timeout $timeout exceeds the remaining deadline")
        // Expiring during the resolution yields the same typed timeout.
        clock.addAndGet(13_000)
        val (same, second) = solverOf(launcher, "https://fixture.invalid/search")
        same.refuse(second, "FLARESOLVERR_FAILED")
        eventually { answers("solver-failed").isNotEmpty() }
        assertEquals(JsonPrimitive(SolverFailure.TIMEOUT), (answers("solver-failed").single()["error"] as JsonObject)["code"])
    }

    @Test
    fun `interactive waits are granted before background ones`() {
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher)
        bridge.receive(need("first"))
        eventually { solves(launcher).size == 1 }
        bridge.receive(need("background"))
        bridge.receive(need("interactive", wait = "interactive", deadline = clock.get() + 60_000))
        val (solver, rid) = solverOf(launcher, "https://fixture.invalid/first")
        solver.grant(rid)
        eventually { solves(launcher).size == 2 }
        assertEquals(JsonPrimitive("https://fixture.invalid/interactive"), solves(launcher)[1]["url"])
    }

    @Test
    fun `raising the limit grants a waiting resolution at once`() {
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher)
        bridge.receive(need("r1"))
        bridge.receive(need("r2"))
        bridge.receive(need("r3"))
        eventually { solves(launcher).size == 1 }
        bridge.limit(2)
        eventually { solves(launcher).size == 2 }
        stays { solves(launcher).size == 2 && bridge.waiting() == 1 }
    }

    @Test
    fun `lowering the limit never interrupts running resolutions`() {
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher, limit = 3)
        (1..4).forEach { bridge.receive(need("r$it")) }
        eventually { solves(launcher).size == 3 }
        bridge.limit(1)
        bridge.tick()
        stays { bridge.busy() == 3 && launcher.started.all { it.isAlive } }
        solverOf(launcher, "https://fixture.invalid/r1").let { (solver, rid) -> solver.grant(rid) }
        eventually { answers("solver-granted").size == 1 }
        stays { solves(launcher).size == 3 }
        solverOf(launcher, "https://fixture.invalid/r2").let { (solver, rid) -> solver.grant(rid) }
        eventually { answers("solver-granted").size == 2 }
        stays { solves(launcher).size == 3 }
        solverOf(launcher, "https://fixture.invalid/r3").let { (solver, rid) -> solver.grant(rid) }
        eventually { solves(launcher).size == 4 }
        // Idle solver processes beyond the new limit are stopped.
        bridge.tick()
        eventually { bridge.processes() == 1 }
    }

    @Test
    fun `without a saved value the queue uses one slot`() {
        val bridge = ProcessSolverBridge(RunnerLaunch(listOf("runner"), development = true), FakeSolverLauncher(), directory)
        closeables += bridge
        assertEquals(1, bridge.limit())
    }

    @Test
    fun `an idle solver process stops after the solver idle period`() {
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher)
        bridge.receive(need("r1"))
        eventually { solves(launcher).size == 1 }
        solverOf(launcher, "https://fixture.invalid/r1").let { (solver, rid) -> solver.grant(rid) }
        eventually { answers("solver-granted").size == 1 && bridge.busy() == 0 }
        clock.addAndGet(Duration.ofMinutes(4).toMillis())
        bridge.tick()
        assertTrue(launcher.started.single().isAlive)
        clock.addAndGet(Duration.ofMinutes(2).toMillis())
        bridge.tick()
        eventually { !launcher.started.single().isAlive }
        assertEquals(0, bridge.processes())
    }

    @Test
    fun `a released wait leaves the queue and a released resolution is discarded`() {
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher)
        bridge.receive(need("r1"))
        bridge.receive(need("r2"))
        eventually { solves(launcher).size == 1 }
        bridge.receive(
            buildJsonObject {
                put("t", "release-solver")
                put("request", "r2")
            },
        )
        bridge.receive(
            buildJsonObject {
                put("t", "release-solver")
                put("request", "r1")
            },
        )
        assertEquals(0, bridge.waiting())
        solverOf(launcher, "https://fixture.invalid/r1").let { (solver, rid) -> solver.grant(rid) }
        eventually { bridge.busy() == 0 }
        stays { toRunner.isEmpty() && solves(launcher).size == 1 }
    }

    @Test
    fun `browsers take a slot and relay calls, observations, decisions and closing`() {
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher)
        bridge.receive(openBrowser("b1"))
        eventually { answers("browser-opened").size == 1 }
        assertEquals(1, bridge.busy())
        bridge.receive(need("r1"))
        stays { solves(launcher).isEmpty() }
        bridge.receive(
            buildJsonObject {
                put("t", "browser-call")
                put("call", "c1")
                put("browser", "b1")
                putJsonObject("request") { put("action", "imageUrls") }
            },
        )
        eventually { answers("browser-result").size == 1 }
        assertEquals(JsonPrimitive("c1"), answers("browser-result").single()["call"])
        val solver = launcher.started.single()
        solver.send(
            buildJsonObject {
                put("t", "browser-observation")
                put("browser", "b1")
                put("observer", "o1")
                putJsonObject("observation") {
                    put("kind", "resource")
                    put("url", "https://fixture.invalid/x.png")
                    put("resourceType", "image")
                }
                put("decision", "d1")
            },
        )
        eventually { answers("browser-observation").size == 1 }
        bridge.receive(
            buildJsonObject {
                put("t", "browser-decision")
                put("browser", "b1")
                put("decision", "d1")
                put("abort", true)
            },
        )
        eventually { solver.received.any { it["t"] == JsonPrimitive("browser-decision") } }
        bridge.receive(
            buildJsonObject {
                put("t", "close-browser")
                put("browser", "b1")
            },
        )
        eventually { answers("browser-closed").size == 1 }
        assertEquals(false, (answers("browser-closed").single()["lost"] as JsonPrimitive).booleanOrNull)
        val close = solver.requests("close-browser").single()
        assertEquals(false, (close["collectCookies"] as JsonPrimitive).booleanOrNull)
        // The browser's slot goes to the waiting resolution, in the same solver process.
        eventually { solves(launcher).size == 1 }
        assertEquals(1, launcher.started.size)
    }

    @Test
    fun `an automatic browser task and a challenge share the limit of one`() {
        val launcher = FakeSolverLauncher { FakeSolver(level = "1.2") }
        val bridge = bridge(launcher)
        bridge.receive(automaticBrowser("task-1"))
        eventually { answers("browser-opened").size == 1 }
        bridge.receive(need("r1"))
        stays { solves(launcher).isEmpty() && bridge.waiting() == 1 }
        val opened =
            launcher.started
                .single()
                .requests("open-browser")
                .single()
        // The solver gets the session only: no wait class, deadline, intervention or person.
        assertFalse("wait" in opened || "deadline" in opened || "interventionId" in opened)
        assertEquals(false, (opened["human"] as JsonPrimitive).booleanOrNull)
        assertTrue(bridge.vnc("intervention-1", "session-b", 1) == null)
        bridge.receive(
            buildJsonObject {
                put("t", "close-browser")
                put("browser", "task-1")
            },
        )
        eventually { solves(launcher).size == 1 }
        assertEquals(1, launcher.started.size)
    }

    @Test
    fun `a browser names its language only to a solver that knows it`() {
        for ((level, language) in listOf("1.2" to null, "1.3" to JsonPrimitive("pt-BR"))) {
            val launcher = FakeSolverLauncher { FakeSolver(level = level) }
            val bridge = bridge(launcher)
            bridge.receive(JsonObject(openBrowser("browser-$level") + ("language" to JsonPrimitive("pt-BR"))))
            eventually {
                launcher.started
                    .singleOrNull()
                    ?.requests("open-browser")
                    ?.size == 1
            }
            val opened =
                launcher.started
                    .single()
                    .requests("open-browser")
                    .single()
            assertEquals(language, opened["language"])
        }
    }

    @Test
    fun `an automatic task waiting interactively closes at its deadline and a cancelled one frees its place`() {
        val launcher = FakeSolverLauncher { FakeSolver(level = "1.2") }
        val bridge = bridge(launcher)
        bridge.receive(need("r1"))
        eventually { solves(launcher).size == 1 }
        bridge.receive(automaticBrowser("late", wait = "interactive", deadline = clock.get() + 5_000))
        bridge.receive(automaticBrowser("left"))
        assertEquals(2, bridge.waiting())
        clock.addAndGet(6_000)
        bridge.tick()
        eventually { answers("browser-closed").isNotEmpty() }
        val closed = answers("browser-closed").single()
        assertEquals(JsonPrimitive("late"), closed["browser"])
        assertEquals(JsonPrimitive(SolverFailure.TIMEOUT), (closed["error"] as JsonObject)["code"])
        // The operation gives up while its task waits: it leaves the queue without opening.
        bridge.receive(
            buildJsonObject {
                put("t", "close-browser")
                put("browser", "left")
            },
        )
        eventually { answers("browser-closed").size == 2 }
        assertEquals(0, bridge.waiting())
        val (solver, rid) = solverOf(launcher, "https://fixture.invalid/r1")
        solver.grant(rid)
        stays {
            launcher.started
                .single()
                .requests("open-browser")
                .isEmpty()
        }
        assertEquals(0, bridge.busy())
    }

    @Test
    fun `an automatic task whose solver cannot open it learns why`() {
        val launcher = FakeSolverLauncher { FakeSolver(level = "1.0") }
        val bridge = bridge(launcher)
        bridge.receive(automaticBrowser("task-1", wait = "interactive", deadline = clock.get() + 60_000))
        eventually { answers("browser-closed").size == 1 }
        val closed = answers("browser-closed").single()
        assertEquals(JsonPrimitive("CHALLENGE_SOLVER_UNAVAILABLE"), (closed["error"] as JsonObject)["code"])
        assertTrue(
            launcher.started
                .single()
                .requests("open-browser")
                .isEmpty(),
        )
        eventually { bridge.busy() == 0 }
    }

    @Test
    fun `a lost browser and an ended solver process are reported to the runner`() {
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher, limit = 2)
        bridge.receive(openBrowser("b1"))
        eventually { answers("browser-opened").size == 1 }
        launcher.started.single().send(
            buildJsonObject {
                put("t", "browser-lost")
                put("browser", "b1")
            },
        )
        eventually { answers("browser-closed").size == 1 }
        assertEquals(true, (answers("browser-closed").single()["lost"] as JsonPrimitive).booleanOrNull)
        bridge.receive(need("r1"))
        eventually { solves(launcher).size == 1 }
        launcher.started.single().exit(1)
        eventually { answers("solver-failed").size == 1 }
        assertEquals(JsonPrimitive(SolverFailure.UNAVAILABLE), (answers("solver-failed").single()["error"] as JsonObject)["code"])
        eventually { bridge.processes() == 0 }
    }

    @Test
    fun `the end of a runner generation kills its solver processes and drops its waits`() {
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher)
        bridge.receive(openBrowser("b1"), generation = 1)
        eventually { answers("browser-opened").size == 1 }
        bridge.receive(need("r1"), generation = 1)
        bridge.onGenerationEnd(1)
        eventually { !launcher.started.single().isAlive }
        assertEquals(0, bridge.waiting())
        bridge.receive(need("r2"), generation = 1)
        assertEquals(0, bridge.waiting(), "messages of an ended generation are ignored")
        stays { toRunner.size == 1 }
    }

    @Test
    fun `a solver refused by the container isolation fails with its typed code`() {
        val launcher = FakeSolverLauncher { FakeSolver(exitCode = RunnerIsolation.EXIT_CODE) }
        val bridge = bridge(launcher)
        bridge.receive(need("r1"))
        eventually { answers("solver-failed").size == 1 }
        assertEquals(JsonPrimitive(RunnerIsolation.CODE), (answers("solver-failed").single()["error"] as JsonObject)["code"])
    }

    @Test
    fun `the solver welcome carries the FlareSolverr settings`() {
        settings = settings.copy(flareSolverrUrl = "http://flaresolverr:8191", flareSolverrTimeout = Duration.ofSeconds(45))
        val launcher = FakeSolverLauncher()
        val bridge = bridge(launcher)
        bridge.receive(need("r1"))
        eventually { solves(launcher).size == 1 }
        val welcome =
            launcher.started
                .single()
                .received
                .first()
        val values = welcome["settings"] as JsonObject
        assertEquals(JsonPrimitive("http://flaresolverr:8191"), values["flareSolverrUrl"])
        assertEquals(45_000L, (values["flareSolverrTimeoutMs"] as JsonPrimitive).longOrNull)
        assertEquals(45_000L, (solves(launcher).single()["timeoutMs"] as JsonPrimitive).longOrNull)
    }
}
