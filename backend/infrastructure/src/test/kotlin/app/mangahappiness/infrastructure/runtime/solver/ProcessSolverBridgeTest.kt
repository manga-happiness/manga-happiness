package app.mangahappiness.infrastructure.runtime.solver

import app.mangahappiness.domain.models.runner.ChallengeSolver
import app.mangahappiness.domain.models.runner.SolverScope
import app.mangahappiness.domain.models.runner.SolverService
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
import kotlinx.serialization.json.putJsonArray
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
    private val flareSolverr = ChallengeSolver("flare", "FlareSolverr", "http://127.0.0.1:8191")
    private val trawl = ChallengeSolver("trawl", "trawl", "http://trawl:8191")
    private var settings = SolverProcessSettings(solvers = listOf(flareSolverr), idlePeriod = Duration.ofMinutes(5))

    /** The level of the runner that receives the answers: automatic browsers exist from 1.2, several solvers from 1.4. */
    private var runnerLevel = "1.2"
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
        val violations = ProcessContract.bundled.validate(runnerLevel, ProcessRole.RUNNER, ProcessDirection.DOWN, header)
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
        exclude: List<String>? = null,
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
        exclude?.let { putJsonArray("exclude") { it.forEach { id -> add(JsonPrimitive(id)) } } }
    }

    private fun needPage(
        request: String,
        solver: ChallengeSolver,
        form: String? = null,
    ) = buildJsonObject {
        put("t", "need-page")
        put("request", request)
        put("sourceId", "source.a")
        put("sessionId", "session-source.a")
        put("sessionGeneration", 1)
        put("url", "https://fixture.invalid/$request")
        put("method", if (form == null) "GET" else "POST")
        form?.let { put("form", it) }
        putJsonObject("identity") {
            put("userAgent", "UA")
            put("policy", "allow-joint-update")
        }
        put("solver", solver.id)
        put("wait", "background")
        put("seed", "b".repeat(32))
    }

    /** A runner and solver processes that know several solvers. */
    private fun several(vararg solvers: ChallengeSolver): FakeSolverLauncher {
        runnerLevel = "1.4"
        settings = settings.copy(solvers = solvers.toList())
        return FakeSolverLauncher { FakeSolver(level = "1.4") }
    }

    private fun endpoint(solve: JsonObject) = (solve["endpoint"] as JsonPrimitive).content

    private fun millis(solve: JsonObject) = (solve["timeoutMs"] as JsonPrimitive).longOrNull!!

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
        settings = settings.copy(solvers = listOf(flareSolverr.copy(enabled = false)))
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
    fun `an older runner gets the first enabled solver only, in the welcome of its solver process`() {
        val first = flareSolverr.copy(url = "http://flaresolverr:8191", timeoutSeconds = 45)
        settings = settings.copy(solvers = listOf(trawl.copy(enabled = false), first, trawl.copy(id = "other")))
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
        assertFalse("endpoint" in solves(launcher).single())
        solverOf(launcher, "https://fixture.invalid/r1").let { (solver, rid) -> solver.grant(rid) }
        eventually { answers("solver-granted").size == 1 }
        assertFalse("solver" in answers("solver-granted").single())

        // Another first solver replaces the process, which learned the previous one in its handshake.
        settings = settings.copy(solvers = listOf(trawl, first))
        bridge.receive(need("r2"))
        eventually { launcher.started.size == 2 && solves(launcher).size == 2 }
        val next =
            launcher.started
                .last()
                .received
                .first()["settings"] as JsonObject
        assertEquals(JsonPrimitive("http://trawl:8191"), next["flareSolverrUrl"])
    }

    @Test
    fun `each attempt goes to the first enabled solver the verification did not try`() {
        val launcher = several(flareSolverr, trawl.copy(id = "off", enabled = false), trawl)
        val bridge = bridge(launcher)
        bridge.receive(need("r1", exclude = emptyList()))
        eventually { solves(launcher).size == 1 }
        assertEquals(flareSolverr.url, endpoint(solves(launcher).single()))
        assertFalse(
            "settings" in
                launcher.started
                    .single()
                    .received
                    .first(),
            "since level 1.4 the handshake names no solver",
        )
        solverOf(launcher, "https://fixture.invalid/r1").let { (solver, rid) -> solver.refuse(rid) }
        eventually { answers("solver-failed").size == 1 }
        assertEquals("""{"id":"flare","name":"FlareSolverr"}""", answers("solver-failed").single()["solver"].toString())

        bridge.receive(need("r2", exclude = listOf("flare")))
        eventually { solves(launcher).size == 2 }
        assertEquals(trawl.url, endpoint(solves(launcher).last()))
        solverOf(launcher, "https://fixture.invalid/r2").let { (solver, rid) -> solver.grant(rid) }
        eventually { answers("solver-granted").size == 1 }
        assertEquals("""{"id":"trawl","name":"trawl"}""", answers("solver-granted").single()["solver"].toString())
        assertEquals(1, launcher.started.size, "another solver needs no other process")

        // None left: the runner learns it without a slot, by an answer that names no solver.
        bridge.receive(need("r3", exclude = listOf("flare", "trawl")))
        eventually { answers("solver-failed").size == 2 }
        assertFalse("solver" in answers("solver-failed").last())
        assertEquals(2, solves(launcher).size)
    }

    @Test
    fun `a new order applies to the next attempt, even one already waiting`() {
        val launcher = several(flareSolverr, trawl)
        val bridge = bridge(launcher)
        bridge.receive(need("r1", exclude = emptyList()))
        eventually { solves(launcher).size == 1 }
        bridge.receive(need("r2", "source.b", exclude = emptyList()))
        settings = settings.copy(solvers = listOf(trawl, flareSolverr))
        solverOf(launcher, "https://fixture.invalid/r1").let { (solver, rid) -> solver.grant(rid) }
        eventually { solves(launcher).size == 2 }
        assertEquals(trawl.url, endpoint(solves(launcher).last()))

        // One whose solvers all left the list fails when its slot comes.
        bridge.receive(need("r3", "source.c", exclude = emptyList()))
        settings = settings.copy(solvers = emptyList())
        solverOf(launcher, "https://fixture.invalid/r2").let { (solver, rid) -> solver.grant(rid) }
        eventually { answers("solver-failed").size == 1 }
        assertFalse("solver" in answers("solver-failed").single())
    }

    @Test
    fun `whoever waits on screen shares the remaining time among the solvers left, and a download does not`() {
        val launcher = several(flareSolverr, trawl)
        val bridge = bridge(launcher, limit = 4)
        bridge.receive(need("search", wait = "interactive", deadline = clock.get() + 90_000, exclude = emptyList()))
        eventually { solves(launcher).size == 1 }
        assertEquals(45_000, millis(solves(launcher).last()))
        clock.addAndGet(45_000)
        bridge.receive(need("search-2", wait = "interactive", deadline = clock.get() + 45_000, exclude = listOf("flare")))
        eventually { solves(launcher).size == 2 }
        assertEquals(45_000, millis(solves(launcher).last()))
        bridge.receive(need("download", exclude = emptyList()))
        eventually { solves(launcher).size == 3 }
        assertEquals(60_000, millis(solves(launcher).last()))
    }

    @Test
    fun `a search is served between two solvers of a download`() {
        val launcher = several(flareSolverr, trawl)
        val bridge = bridge(launcher)
        bridge.receive(need("download", exclude = emptyList()))
        eventually { solves(launcher).size == 1 }
        bridge.receive(need("search", "source.b", wait = "interactive", deadline = clock.get() + 60_000, exclude = emptyList()))
        solverOf(launcher, "https://fixture.invalid/download").let { (solver, rid) -> solver.refuse(rid) }
        eventually { answers("solver-failed").size == 1 }
        bridge.receive(need("download-2", exclude = listOf("flare")))
        eventually { solves(launcher).size == 2 }
        assertEquals(JsonPrimitive("https://fixture.invalid/search"), solves(launcher).last()["url"])
        solverOf(launcher, "https://fixture.invalid/search").let { (solver, rid) -> solver.grant(rid) }
        eventually { solves(launcher).size == 3 }
        assertEquals(trawl.url, endpoint(solves(launcher).last()))
    }

    @Test
    fun `a page waits for a slot, goes to its own solver and comes back as file names`() {
        val launcher = several(flareSolverr, trawl)
        val bridge = bridge(launcher)

        fun pages() = launcher.started.flatMap { it.requests("deliver-page") }
        bridge.receive(need("r1", exclude = emptyList()))
        eventually { solves(launcher).size == 1 }
        bridge.receive(needPage("chapters", trawl, form = "action=chapters"))
        stays { pages().isEmpty() && bridge.waiting() == 1 }
        solverOf(launcher, "https://fixture.invalid/r1").let { (solver, rid) -> solver.grant(rid) }
        eventually { pages().size == 1 }
        val asked = pages().single()
        assertEquals(trawl.url, endpoint(asked))
        assertEquals(JsonPrimitive("POST"), asked["method"])
        assertEquals(JsonPrimitive("action=chapters"), asked["form"])
        assertEquals(60_000, millis(asked))
        launcher.started.single().deliver(rid(asked))
        eventually { answers("page-ready").size == 1 }
        assertEquals(setOf("t", "request", "page", "delivery"), answers("page-ready").single().keys)

        // The solver left the list: nobody delivers its pages, and no slot is taken.
        settings = settings.copy(solvers = listOf(flareSolverr))
        bridge.receive(needPage("gone", trawl))
        eventually { answers("solver-failed").size == 1 }
        assertFalse("solver" in answers("solver-failed").single())
        assertEquals(1, pages().size)
    }

    @Test
    fun `a page nobody waits for leaves the queue`() {
        val launcher = several(trawl)
        val bridge = bridge(launcher)
        bridge.receive(need("r1", exclude = emptyList()))
        eventually { solves(launcher).size == 1 }
        bridge.receive(needPage("left", trawl))
        eventually { bridge.waiting() == 1 }
        bridge.receive(
            buildJsonObject {
                put("t", "release-solver")
                put("request", "left")
            },
        )
        assertEquals(0, bridge.waiting())
        solverOf(launcher, "https://fixture.invalid/r1").let { (solver, rid) -> solver.grant(rid) }
        eventually { bridge.busy() == 0 }
        assertTrue(
            launcher.started
                .single()
                .requests("deliver-page")
                .isEmpty(),
        )
    }

    private val checker = trawl.copy(service = SolverService.TRAWL, scopes = SolverScope.entries.toSet())

    /** A runner and solver processes that pass the checks of a site in the browser of a solver. */
    private fun checking(
        vararg solvers: ChallengeSolver,
        refuses: Boolean = false,
    ): FakeSolverLauncher {
        runnerLevel = "1.5"
        settings = settings.copy(solvers = solvers.toList())
        return FakeSolverLauncher { FakeSolver(level = "1.5", refusesBrowsers = refuses) }
    }

    private fun siteCheck(
        browser: String,
        exclude: List<String> = emptyList(),
        wait: String = "background",
        deadline: Long? = null,
    ) = JsonObject(
        automaticBrowser(browser, wait, deadline) +
            buildJsonObject {
                put("siteCheck", true)
                putJsonArray("exclude") { exclude.forEach { add(JsonPrimitive(it)) } }
                put("timeoutMs", 120_000)
            },
    )

    private fun close(browser: String) =
        buildJsonObject {
            put("t", "close-browser")
            put("browser", browser)
        }

    private fun opened(launcher: FakeSolverLauncher) = launcher.started.flatMap { it.requests("open-browser") }

    private fun solverId(answer: JsonObject) = ((answer["solver"] as? JsonObject)?.get("id") as? JsonPrimitive)?.content

    private fun errorCode(answer: JsonObject) = ((answer["error"] as? JsonObject)?.get("code") as? JsonPrimitive)?.content

    @Test
    fun `each request uses only the solvers with its scope`() {
        val challenges = flareSolverr.copy(scopes = setOf(SolverScope.CHALLENGES))
        val checksOnly = checker.copy(id = "checks", name = "Checks", url = "http://checks:8191", scopes = setOf(SolverScope.SITE_CHECKS))
        val launcher = checking(checksOnly, challenges)
        val bridge = bridge(launcher, limit = 3)
        bridge.receive(need("r1", exclude = emptyList()))
        eventually { solves(launcher).size == 1 }
        assertEquals(challenges.url, endpoint(solves(launcher).single()))
        bridge.receive(needPage("p1", challenges))
        eventually { answers("solver-failed").size == 1 }
        assertFalse("solver" in answers("solver-failed").single(), "a solver without the pages scope delivers none")

        bridge.receive(siteCheck("b1"))
        eventually { opened(launcher).size == 1 }
        assertEquals(checksOnly.url, endpoint(opened(launcher).single()))

        // The scope of the next attempt is the saved one, without any restart.
        settings = settings.copy(solvers = listOf(checker, challenges))
        bridge.receive(needPage("p2", checker))
        eventually { launcher.started.flatMap { it.requests("deliver-page") }.size == 1 }
    }

    @Test
    fun `the browser of a site check opens in its solver and names it`() {
        val launcher = checking(flareSolverr, checker)
        val bridge = bridge(launcher)
        bridge.receive(siteCheck("b1"))
        eventually { answers("browser-opened").size == 1 }
        val asked = opened(launcher).single()
        assertEquals(JsonPrimitive("TRAWL"), asked["service"])
        assertEquals(checker.url, endpoint(asked))
        assertEquals(60_000, millis(asked))
        assertTrue(listOf("siteCheck", "exclude", "wait", "deadline").none { it in asked })
        val answer = answers("browser-opened").single()
        assertEquals("trawl", solverId(answer))
        assertEquals(JsonPrimitive("Solver browser/1"), answer["userAgent"])
        assertFalse(answer.toString().contains(checker.url))

        bridge.receive(close("b1"))
        eventually { answers("browser-closed").size == 1 && bridge.busy() == 0 }
        assertEquals(JsonPrimitive(false), answers("browser-closed").single()["lost"])
    }

    @Test
    fun `a site check without a solver left never takes a slot`() {
        val launcher = checking(flareSolverr, checker.copy(enabled = false))
        val bridge = bridge(launcher)
        bridge.receive(siteCheck("b1"))
        eventually { answers("browser-closed").size == 1 }
        settings = settings.copy(solvers = listOf(checker))
        bridge.receive(siteCheck("b2", exclude = listOf("trawl")))
        eventually { answers("browser-closed").size == 2 }
        for (answer in answers("browser-closed")) {
            assertEquals("CHALLENGE_SOLVER_UNAVAILABLE", errorCode(answer))
            assertEquals(null, solverId(answer))
        }
        assertTrue(launcher.started.isEmpty())
    }

    @Test
    fun `a solver that cannot open the browser of a site check is named`() {
        val launcher = checking(checker, refuses = true)
        val bridge = bridge(launcher)
        bridge.receive(siteCheck("b1"))
        eventually { answers("browser-closed").size == 1 }
        assertEquals("trawl", solverId(answers("browser-closed").single()))
        assertEquals("CHALLENGE_SOLVER_FAILED", errorCode(answers("browser-closed").single()))
        eventually { bridge.busy() == 0 }
    }

    @Test
    fun `a site check has the time of one attempt, shared only among the solvers for it`() {
        val launcher = checking(flareSolverr, checker, checker.copy(id = "second", name = "Second", url = "http://second:8191"))
        val bridge = bridge(launcher, limit = 2)
        bridge.receive(siteCheck("b1", wait = "interactive", deadline = clock.get() + 80_000))
        eventually { opened(launcher).size == 1 }
        assertEquals(40_000, millis(opened(launcher).single()))

        // Someone who waits until almost now gets its browser closed when the time ends, with the reason and the solver.
        bridge.receive(siteCheck("b2", exclude = listOf("trawl"), wait = "interactive", deadline = clock.get() + 1_000))
        eventually { answers("browser-closed").size == 1 }
        val closed = answers("browser-closed").single()
        assertEquals("second", solverId(closed))
        assertEquals("CHALLENGE_SOLVER_TIMEOUT", errorCode(closed))
        assertEquals(1, launcher.started.flatMap { it.requests("close-browser") }.size)
        eventually { bridge.busy() == 1 }
    }

    @Test
    fun `a reader is served before a download that waits for a site check`() {
        val launcher = checking(checker)
        val bridge = bridge(launcher)
        bridge.receive(siteCheck("running"))
        eventually { opened(launcher).size == 1 }
        bridge.receive(siteCheck("download"))
        bridge.receive(siteCheck("reader", wait = "interactive", deadline = clock.get() + 60_000))
        bridge.receive(siteCheck("left"))
        eventually { bridge.waiting() == 3 }
        bridge.receive(close("left"))
        eventually { bridge.waiting() == 2 }
        bridge.receive(close("running"))
        eventually { opened(launcher).size == 2 }
        assertEquals(JsonPrimitive("reader"), opened(launcher).last()["browser"])
    }

    @Test
    fun `the end of the solver process names the solver of the site check it held`() {
        val launcher = checking(checker)
        val bridge = bridge(launcher)
        bridge.receive(siteCheck("b1"))
        eventually { answers("browser-opened").size == 1 }
        launcher.started.single().exit(1)
        eventually { answers("browser-closed").size == 1 }
        assertEquals("trawl", solverId(answers("browser-closed").single()))
        assertEquals(JsonPrimitive(true), answers("browser-closed").single()["lost"])
    }
}
