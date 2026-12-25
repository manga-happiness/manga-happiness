package app.mangahappiness.infrastructure.runtime.solver

import app.mangahappiness.application.models.BrowserUserAgent
import app.mangahappiness.application.models.BrowserUserAgentOrigin
import app.mangahappiness.application.ports.BrowserUserAgentProbe
import app.mangahappiness.domain.models.source.ChallengeSolverSettings
import app.mangahappiness.infrastructure.runtime.browser.VncBrowserTransport
import app.mangahappiness.infrastructure.runtime.channel.ContractLevels
import app.mangahappiness.infrastructure.runtime.channel.ProcessContract
import app.mangahappiness.infrastructure.runtime.channel.ProcessMessage
import app.mangahappiness.infrastructure.runtime.process.RunnerEnvironment
import app.mangahappiness.infrastructure.runtime.process.RunnerIsolation
import app.mangahappiness.infrastructure.runtime.process.RunnerLaunchSource
import app.mangahappiness.infrastructure.runtime.process.RunnerProcessLauncher
import app.mangahappiness.infrastructure.runtime.process.SolverBridge
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The challenge solver queue and the bridge between the runner and the solver processes.
 *
 * One global queue holds every resolution (`need-solver`) and every browser (`open-browser`) of
 * every source; at most [limit] of them hold a slot at once, each slot being one solver process
 * (started on demand, reused when idle, stopped after [SolverProcessSettings.idlePeriod] without a
 * resolution or browser). Interactive waits go first, FIFO within a class. An interactive wait
 * consumes its operation deadline: expiring in the queue answers `CHALLENGE_SOLVER_TIMEOUT`
 * without calling the solver, and a granted one gets at most the remaining time. Changing the
 * limit applies at once: an increase grants waiting entries, a decrease never interrupts what runs.
 *
 * Browser calls, decisions and observations are relayed between the runner generation that opened
 * the browser and the solver process that holds it. Cookies never pass here: seeds and results are
 * one-use delivery file names. The end of a runner generation drops its waiting entries and kills
 * the solver processes serving it; the end of a solver process fails its resolution or reports its
 * browser lost.
 *
 * It also answers which User-Agent the runner and the challenge browser share ([probe]): a background
 * entry that holds a slot only while its solver process asks FlareSolverr (or reads its Chromium), and
 * every FlareSolverr solution reports the User-Agent it came with to [solvedUserAgent].
 */
class ProcessSolverBridge(
    /** The runner's launch source: solvers run the same command (bundled, release or development) plus `solver`. */
    private val launch: RunnerLaunchSource,
    private val launcher: RunnerProcessLauncher,
    private val runtimeDirectory: Path,
    private val settings: () -> SolverProcessSettings = { SolverProcessSettings() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val contract: ProcessContract = ProcessContract.bundled,
    private val host: Map<String, String> = System.getenv(),
    /** Added to the solver environment; only tests use it (`MANGA_SOLVER_HEADLESS`). */
    private val extraEnvironment: Map<String, String> = emptyMap(),
    initialLimit: Int = ChallengeSolverSettings.DEFAULT_CONCURRENCY,
    /** Receives the User-Agent of every FlareSolverr solution: FlareSolverr's own, which may have changed. */
    private val solvedUserAgent: (String) -> Unit = {},
) : SolverBridge,
    BrowserUserAgentProbe,
    SolverProcessListener,
    VncBrowserTransport.VncTargets,
    AutoCloseable {
    private enum class Kind { SOLVE, BROWSER, PROBE }

    private enum class Phase { WAITING, RUNNING, DONE }

    private class Entry(
        val kind: Kind,
        val key: String,
        val generation: Long,
        val header: JsonObject,
        val reply: (JsonObject) -> Unit,
        val interactive: Boolean,
        val deadline: Long?,
        val sequence: Long,
    ) {
        var phase = Phase.WAITING
        var slot: Slot? = null
        val answered = AtomicBoolean()
        var opened = false
        var vnc = false
        var closeRequested = false
        var closing = false
        val connections = mutableListOf<AutoCloseable>()

        fun text(name: String): String? = (header[name] as? JsonPrimitive)?.content

        /** The browser of a source's automatic task (level 1.2): no intervention, display or person. */
        val automatic: Boolean get() = kind == Kind.BROWSER && "interventionId" !in header
    }

    private class Slot(
        val id: Long,
    ) {
        var process: SolverProcess? = null
        var entry: Entry? = null
        var idleSince = 0L

        /** The FlareSolverr address and timeout its process got in its welcome. */
        var flareSolverr: Pair<String?, Duration>? = null
    }

    private val lock = ReentrantLock()
    private val waiting = mutableListOf<Entry>()
    private val solves = HashMap<String, Entry>()
    private val browsers = HashMap<String, Entry>()
    private val slots = mutableListOf<Slot>()
    private val endedGenerations = LinkedHashSet<Long>()
    private var sequence = 0L
    private var slotIds = 0L
    private var closed = false

    private val io: ExecutorService = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("solver-bridge-", 0).factory())
    private val toRunner: ExecutorService =
        Executors.newSingleThreadExecutor { Thread(it, "solver-bridge-runner").apply { isDaemon = true } }
    private val timer =
        ScheduledThreadPoolExecutor(1) { Thread(it, "solver-bridge-timer").apply { isDaemon = true } }.apply {
            removeOnCancelPolicy = true
        }
    private var ticking: ScheduledFuture<*>? = null

    @Volatile private var currentLimit = initialLimit.coerceIn(1, ChallengeSolverSettings.MAX_CONCURRENCY)

    /** Slots in use: resolutions and browsers holding a solver process (including ones still starting). */
    fun busy(): Int = lock.withLock { slots.count { it.entry != null } }

    /** Solver processes alive or starting. */
    fun processes(): Int = lock.withLock { slots.size }

    /** Entries waiting for a slot. */
    fun waiting(): Int = lock.withLock { waiting.size }

    /** The slot limit in force. */
    fun limit(): Int = currentLimit

    /** Applies a new slot limit at once: waiting entries are granted up to it, running ones are never interrupted. */
    fun limit(value: Int) {
        currentLimit = value.coerceIn(1, ChallengeSolverSettings.MAX_CONCURRENCY)
        dispatch()
    }

    /** Starts the periodic [tick] (deadline expiry and idle stop). */
    fun start(period: Duration = Duration.ofSeconds(1)) {
        lock.withLock {
            if (ticking != null || closed) return
            ticking = timer.scheduleWithFixedDelay({ runCatching { tick() } }, period.toMillis(), period.toMillis(), TimeUnit.MILLISECONDS)
        }
    }

    /** Expires interactive waits past their deadline and stops idle solver processes (and idle ones beyond the limit). */
    fun tick() {
        expire()
        val now = clock()
        val idle = settings().idlePeriod.toMillis()
        val stopping =
            lock.withLock {
                val free = slots.filter { it.entry == null && it.process != null }
                var extra = (slots.size - currentLimit).coerceAtLeast(0)
                val chosen =
                    free.filter { slot ->
                        when {
                            extra > 0 -> {
                                extra--
                                true
                            }

                            idle > 0 && now - slot.idleSince >= idle -> {
                                true
                            }

                            else -> {
                                false
                            }
                        }
                    }
                slots.removeAll(chosen.toSet())
                chosen.mapNotNull { it.process }
            }
        stopping.forEach { process ->
            logger.info("Stopping idle solver process solver={}", process.id)
            execute { process.stop(settings().stopTimeout) }
        }
    }

    override fun onMessage(
        generation: Long,
        message: ProcessMessage,
        reply: (JsonObject) -> Unit,
    ) {
        if (lock.withLock { generation in endedGenerations || closed }) return
        val header = message.header
        when (message.type) {
            "need-solver" -> {
                needSolver(generation, header, reply)
            }

            "release-solver" -> {
                releaseSolver(generation, text(header, "request"))
            }

            "open-browser" -> {
                openBrowser(generation, header, reply)
            }

            "browser-call" -> {
                call(generation, header, reply)
            }

            "close-browser" -> {
                closeBrowser(generation, text(header, "browser"), reply)
            }

            "browser-decision" -> {
                decide(generation, header)
            }

            else -> {}
        }
    }

    override fun onGenerationEnd(generation: Long) {
        val (killed, entries) =
            lock.withLock {
                endedGenerations += generation
                while (endedGenerations.size > MAX_ENDED_GENERATIONS) endedGenerations.remove(endedGenerations.first())
                val dropped = mutableListOf<Entry>()
                waiting.removeAll { (it.generation == generation).also { ended -> if (ended) dropped += it } }
                solves.values.removeAll { it.generation == generation }
                browsers.values.removeAll { (it.generation == generation).also { ended -> if (ended) dropped += it } }
                val serving = slots.filter { it.entry?.generation == generation }
                serving.forEach { slot -> slot.entry?.let { dropped += it } }
                dropped.forEach {
                    it.answered.set(true)
                    it.phase = Phase.DONE
                }
                serving.mapNotNull { it.process } to dropped.distinct()
            }
        entries.forEach(::closeConnections)
        killed.forEach { it.kill() }
    }

    // Solver process events.

    override fun observation(
        process: SolverProcess,
        header: JsonObject,
    ) {
        val entry = lock.withLock { browsers[text(header, "browser")]?.takeIf { it.slot?.process === process } } ?: return
        send(entry, header)
    }

    override fun browserLost(
        process: SolverProcess,
        browser: String,
    ) {
        val entry =
            lock.withLock {
                browsers[browser]?.takeIf { it.slot?.process === process }?.also { browsers.remove(browser) }
            } ?: return
        closeConnections(entry)
        finish(entry, browserClosed(browser, null, lost = true))
        release(entry)
    }

    override fun ended(process: SolverProcess) {
        // A process that never completed its handshake is handled by [start], which knows why it failed.
        if (process.handshake.isCompletedExceptionally) return
        val entry =
            lock.withLock {
                val slot = slots.firstOrNull { it.process === process } ?: return
                slots.remove(slot)
                val entry = slot.entry
                slot.entry = null
                if (entry?.kind == Kind.BROWSER) browsers.remove(entry.key)
                if (entry?.kind == Kind.SOLVE) solves.remove(solveKey(entry.generation, entry.key))
                entry
            }
        logger.info("Solver process ended solver={}", process.id)
        if (entry != null) {
            when (entry.kind) {
                Kind.SOLVE -> {
                    finish(entry, failed(entry, unavailable()))
                }

                Kind.BROWSER -> {
                    closeConnections(entry)
                    finish(entry, browserClosed(entry.key, null, lost = true))
                }

                Kind.PROBE -> {
                    finish(entry, buildJsonObject { put("t", "probe-failed") })
                }
            }
        }
        dispatch()
    }

    // Remote browser access.

    /**
     * The RFB socket of the open browser of [interventionId], when it belongs to [sessionId] at
     * [sessionGeneration], its runner generation is alive and its solver started a display.
     */
    override fun vnc(
        interventionId: String,
        sessionId: String,
        sessionGeneration: Long,
    ): SolverVncTarget? =
        lock.withLock {
            browsers.values
                .firstOrNull { entry ->
                    entry.opened && !entry.closing && entry.vnc && entry.generation !in endedGenerations &&
                        entry.text("interventionId") == interventionId && entry.text("sessionId") == sessionId &&
                        (entry.header["sessionGeneration"] as? JsonPrimitive)?.longOrNull == sessionGeneration
                }?.let { SolverVncTarget(it.key, socketPath(it.key)) }
        }

    /** Ties [connection] to [browser] so it closes with it; false when the browser is no longer open. */
    override fun track(
        browser: String,
        connection: AutoCloseable,
    ): Boolean =
        lock.withLock {
            val entry = browsers[browser]?.takeIf { it.opened && !it.closing } ?: return false
            entry.connections += connection
            true
        }

    override fun untrack(
        browser: String,
        connection: AutoCloseable,
    ) {
        lock.withLock { browsers[browser]?.connections?.remove(connection) }
    }

    /** Socket the solver's x11vnc listens on for [browser] (see `virtual-display.ts`). */
    fun socketPath(browser: String): Path =
        runtimeDirectory
            .toAbsolutePath()
            .normalize()
            .resolve("vnc")
            .resolve(browser.replace(UNSAFE, "_") + ".sock")

    override fun close() {
        val processes =
            lock.withLock {
                closed = true
                ticking?.cancel(false)
                val all = slots.mapNotNull { it.process }
                slots.clear()
                waiting.clear()
                all
            }
        processes.forEach { it.kill() }
        timer.shutdownNow()
        io.shutdownNow()
        toRunner.shutdown()
    }

    // Runner messages.

    private fun needSolver(
        generation: Long,
        header: JsonObject,
        reply: (JsonObject) -> Unit,
    ) {
        val interactive = text(header, "wait") == "interactive"
        val deadline = if (interactive) (header["deadline"] as? JsonPrimitive)?.longOrNull else null
        val request = text(header, "request")
        val entry = Entry(Kind.SOLVE, request, generation, header, reply, interactive, deadline, 0)
        if (settings().flareSolverrUrl.isNullOrBlank()) {
            fail(entry, unavailable())
            return
        }
        if (deadline != null && deadline - clock() < MIN_TIMEOUT_MILLIS) {
            // Already past (or too close to) its deadline: it never takes a slot.
            fail(entry, timedOut())
            return
        }
        lock.withLock {
            val queued = Entry(Kind.SOLVE, request, generation, header, reply, interactive, deadline, ++sequence)
            solves[solveKey(generation, request)] = queued
            waiting += queued
        }
        if (deadline != null) schedule((deadline - clock()).coerceAtLeast(0)) { expire() }
        dispatch()
    }

    private fun releaseSolver(
        generation: Long,
        request: String,
    ) {
        lock.withLock {
            val entry = solves.remove(solveKey(generation, request)) ?: return
            entry.answered.set(true)
            if (entry.phase == Phase.WAITING) {
                waiting.remove(entry)
                entry.phase = Phase.DONE
            }
            // A running resolution keeps its slot until the solver answers; the answer is discarded.
        }
        dispatch()
    }

    /**
     * A browser of an intervention waits as interactive work. The browser of an automatic task (no
     * `interventionId`) waits by its operation's wait class, and an interactive one only until its
     * deadline, like a resolution: it then closes with `CHALLENGE_SOLVER_TIMEOUT` without opening.
     */
    private fun openBrowser(
        generation: Long,
        header: JsonObject,
        reply: (JsonObject) -> Unit,
    ) {
        val browser = text(header, "browser")
        val automatic = "interventionId" !in header
        val interactive = !automatic || text(header, "wait") == "interactive"
        val deadline = if (automatic && interactive) (header["deadline"] as? JsonPrimitive)?.longOrNull else null
        if (deadline != null && deadline - clock() < MIN_TIMEOUT_MILLIS && lock.withLock { browser !in browsers }) {
            write(generation, reply, browserClosed(browser, null, lost = true, timedOut().error))
            return
        }
        val duplicate =
            lock.withLock {
                if (browser in browsers) {
                    true
                } else {
                    browsers[browser] =
                        Entry(Kind.BROWSER, browser, generation, header, reply, interactive, deadline, ++sequence).also { waiting += it }
                    false
                }
            }
        if (duplicate) {
            write(generation, reply, browserClosed(browser, null, lost = true))
            return
        }
        if (deadline != null) schedule((deadline - clock()).coerceAtLeast(0)) { expire() }
        dispatch()
    }

    private fun closeBrowser(
        generation: Long,
        browser: String,
        reply: (JsonObject) -> Unit,
    ) {
        var finishNow: Entry? = null
        var closeNow: Entry? = null
        val known =
            lock.withLock {
                val entry = browsers[browser]?.takeIf { it.generation == generation } ?: return@withLock false
                when {
                    entry.phase == Phase.WAITING -> {
                        waiting.remove(entry)
                        browsers.remove(browser)
                        entry.phase = Phase.DONE
                        finishNow = entry
                    }

                    entry.opened -> {
                        closeNow = entry
                    }

                    else -> {
                        entry.closeRequested = true
                    }
                }
                true
            }
        if (!known) {
            write(generation, reply, browserClosed(browser, null, lost = false))
            return
        }
        finishNow?.let { finish(it, browserClosed(browser, null, lost = false)) }
        closeNow?.let(::closeInSolver)
    }

    private fun call(
        generation: Long,
        header: JsonObject,
        reply: (JsonObject) -> Unit,
    ) {
        val call = text(header, "call")
        val browser = text(header, "browser")
        val (entry, process) =
            lock.withLock {
                val entry = browsers[browser]?.takeIf { it.generation == generation && it.opened && !it.closing }
                entry to entry?.slot?.process
            }
        if (entry == null || process == null) {
            write(generation, reply, browserError(call, SolverFailure.error(SolverFailure.BROWSER_LOST, "The browser is no longer open")))
            return
        }
        val fields =
            buildJsonObject {
                put("browser", browser)
                put("request", header["request"] as JsonElement)
            }
        process
            .request("browser", fields)
            .orTimeout(CALL_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
            .whenComplete { data, error ->
                val answer =
                    if (data != null) {
                        buildJsonObject {
                            put("t", "browser-result")
                            put("call", call)
                            put("result", data)
                        }
                    } else {
                        browserError(call, failure(error, SolverFailure.of(SolverFailure.BROWSER_LOST, "The browser call timed out")).error)
                    }
                write(generation, entry.reply, answer)
            }
    }

    private fun decide(
        generation: Long,
        header: JsonObject,
    ) {
        val process = lock.withLock { browsers[text(header, "browser")]?.takeIf { it.generation == generation }?.slot?.process }
        process?.decide(header)
    }

    // Queue.

    private fun dispatch() {
        val grants =
            lock.withLock {
                if (closed) return
                val granted = mutableListOf<Entry>()
                while (waiting.isNotEmpty() && slots.count { it.entry != null } < currentLimit) {
                    val next = waiting.minWith(compareBy<Entry>({ !it.interactive }, { it.sequence }))
                    waiting.remove(next)
                    val slot =
                        slots.firstOrNull { it.entry == null && it.process?.isOpen == true }
                            ?: Slot(++slotIds).also { slots += it }
                    slot.entry = next
                    next.slot = slot
                    next.phase = Phase.RUNNING
                    granted += next
                }
                granted
            }
        grants.forEach { entry -> execute { run(entry) } }
    }

    private fun run(entry: Entry) {
        val slot = checkNotNull(entry.slot)
        val config = settings()
        // A process welcomed with another FlareSolverr address or timeout is replaced before it serves anything.
        val stale =
            lock.withLock {
                slot.process?.takeIf { slot.flareSolverr != config.flareSolverrUrl to config.flareSolverrTimeout }?.also {
                    slot.process = null
                }
            }
        stale?.let { execute { it.stop(config.stopTimeout) } }
        val process = lock.withLock { slot.process } ?: start(slot) ?: return
        if (entry.answered.get()) {
            // Released or dropped while its solver process started.
            release(entry)
            return
        }
        when (entry.kind) {
            Kind.SOLVE -> solve(entry, process)
            Kind.BROWSER -> open(entry, process)
            Kind.PROBE -> probe(entry, process)
        }
    }

    /** Starts the solver process of [slot] and waits for its handshake; null (after failing the slot's entry) when it cannot start. */
    private fun start(slot: Slot): SolverProcess? {
        val config = settings()
        val child =
            try {
                Files.createDirectories(runtimeDirectory)
                val start = launch.next()
                launcher.start(
                    start.launch.with(listOf(SOLVER_ARGUMENT)),
                    RunnerEnvironment.build(runtimeDirectory, start.launch.development, host, start = start.environment) + extraEnvironment,
                    runtimeDirectory,
                )
            } catch (_: IOException) {
                null
            } catch (_: RuntimeException) {
                // No launch command could be chosen (for example a release that cannot be read).
                null
            }
        if (child == null) {
            val entry =
                lock.withLock {
                    slots.remove(slot)
                    slot.entry.also { slot.entry = null }
                }
            logger.warn("Solver process could not start")
            entry?.let { failStart(it, unavailable()) }
            dispatch()
            return null
        }
        val process = SolverProcess(slot.id, child, contract, { level -> welcome(level, config) }, this, clock)
        lock.withLock {
            slot.process = process
            slot.flareSolverr = config.flareSolverrUrl to config.flareSolverrTimeout
        }
        process.start()
        val started =
            try {
                process.handshake.get(config.handshakeTimeout.toMillis(), TimeUnit.MILLISECONDS)
                true
            } catch (_: ExecutionException) {
                false
            } catch (_: TimeoutException) {
                false
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        if (!started) {
            val failure =
                if (RunnerIsolation.refused(child)) {
                    SolverFailure.of(RunnerIsolation.CODE, "Runner isolation is unavailable")
                } else {
                    unavailable()
                }
            logger.warn("Solver process failed its handshake solver={} code={}", slot.id, failure.code)
            process.kill()
            val entry =
                lock.withLock {
                    slots.remove(slot)
                    slot.entry.also { slot.entry = null }
                }
            entry?.let { failStart(it, failure) }
            dispatch()
            return null
        }
        logger.info("Solver process {} is ready", slot.id)
        return process
    }

    /** Fails the entry whose solver process could not start: a resolution fails, a browser is lost. */
    private fun failStart(
        entry: Entry,
        failure: SolverFailure,
    ) {
        when (entry.kind) {
            Kind.SOLVE -> {
                fail(entry, failure)
            }

            Kind.BROWSER -> {
                lock.withLock { browsers.remove(entry.key) }
                // An automatic task learns why: it fails as a browser that is unavailable.
                finish(entry, browserClosed(entry.key, null, lost = true, failure.error.takeIf { entry.automatic }))
            }

            Kind.PROBE -> {
                finish(entry, buildJsonObject { put("t", "probe-failed") })
            }
        }
        lock.withLock { entry.phase = Phase.DONE }
    }

    /**
     * The User-Agent to share, from a solver process: FlareSolverr's own, or its Chromium's without a reachable
     * FlareSolverr. It waits in the queue as background work; blocks until answered or [PROBE_TIMEOUT].
     */
    override fun probe(): BrowserUserAgent {
        val answer = CompletableFuture<JsonObject>()
        val entry =
            lock.withLock {
                check(!closed) { "The solver bridge is closed" }
                Entry(
                    Kind.PROBE,
                    "probe-${++sequence}",
                    PROBE_GENERATION,
                    JsonObject(emptyMap()),
                    { answer.complete(it) },
                    false,
                    null,
                    sequence,
                ).also { waiting += it }
            }
        dispatch()
        val header =
            try {
                answer.get(PROBE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                lock.withLock { if (waiting.remove(entry)) entry.phase = Phase.DONE }
                throw SolverFailure.of(SolverFailure.TIMEOUT, "The solver did not report its User-Agent")
            } catch (_: ExecutionException) {
                throw unavailable()
            }
        val data = header["data"] as? JsonObject ?: throw unavailable()
        val origin =
            if ((data["origin"] as? JsonPrimitive)?.content ==
                "flaresolverr"
            ) {
                BrowserUserAgentOrigin.FLARESOLVERR
            } else {
                BrowserUserAgentOrigin.BROWSER
            }
        return BrowserUserAgent((data["userAgent"] as JsonPrimitive).content, origin, observedAt = clock())
    }

    private fun probe(
        entry: Entry,
        process: SolverProcess,
    ) {
        process
            .request("user-agent", JsonObject(emptyMap()))
            .orTimeout(PROBE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
            .whenComplete { data, _ ->
                finish(
                    entry,
                    buildJsonObject {
                        put("t", if (data != null) "user-agent" else "probe-failed")
                        data?.let { put("data", it) }
                    },
                )
                release(entry)
            }
    }

    private fun solve(
        entry: Entry,
        process: SolverProcess,
    ) {
        val deadline = entry.deadline
        val timeout =
            if (entry.interactive && deadline != null) {
                val remaining = deadline - clock()
                if (remaining < MIN_TIMEOUT_MILLIS) {
                    fail(entry, timedOut())
                    release(entry)
                    return
                }
                remaining.coerceAtMost(MAX_TIMEOUT_MILLIS)
            } else {
                settings().flareSolverrTimeout.toMillis()
            }
        val fields =
            buildJsonObject {
                listOf("sourceId", "url", "identity", "seed").forEach { name -> entry.header[name]?.let { put(name, it) } }
                put("timeoutMs", timeout)
            }
        val answer = process.request("solve", fields)
        val watchdog =
            schedule(timeout + GRACE_MILLIS) {
                // The solver overran its own timeout: its slot is recycled.
                if (answer.completeExceptionally(timedOut())) process.kill()
            }
        answer.whenComplete { data, error ->
            watchdog?.cancel(false)
            if (data != null) {
                (data["userAgent"] as? JsonPrimitive)?.content?.let { userAgent -> execute { solvedUserAgent(userAgent) } }
                finish(
                    entry,
                    buildJsonObject {
                        put("t", "solver-granted")
                        put("request", entry.key)
                        put("userAgent", data["userAgent"] as JsonElement)
                        put("delivery", data["delivery"] as JsonElement)
                        // Whether FlareSolverr met a challenge: without one, the runner knows a person would not help.
                        data["challenge"]?.let { put("challenge", it) }
                    },
                )
            } else {
                fail(entry, failure(error, unavailable()))
            }
            release(entry)
        }
    }

    private fun open(
        entry: Entry,
        process: SolverProcess,
    ) {
        val level = process.agreedLevel
        if (entry.automatic && (level == null || !ContractLevels.atLeast(level, ContractLevels.LEVEL_1_2))) {
            // A solver process of an earlier level has no automatic browsers.
            lock.withLock { browsers.remove(entry.key) }
            finish(entry, browserClosed(entry.key, null, lost = true, unavailable().error))
            release(entry)
            return
        }
        // The wait class and deadline are the queue's: the solver gets the browser session only.
        val session = JsonObject(entry.header - "t" - "wait" - "deadline")
        val fields = level?.let { ContractLevels.browserSession(session, it) } ?: session
        process
            .request("open-browser", fields)
            .orTimeout(OPEN_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
            .whenComplete { data, error ->
                if (data != null) {
                    val close =
                        lock.withLock {
                            entry.opened = true
                            entry.vnc = (data["vnc"] as? JsonPrimitive)?.booleanOrNull == true
                            entry.closeRequested
                        }
                    if (entry.answered.get()) return@whenComplete
                    if (close) {
                        closeInSolver(entry)
                    } else {
                        send(
                            entry,
                            buildJsonObject {
                                put("t", "browser-opened")
                                put("browser", entry.key)
                            },
                        )
                    }
                } else {
                    lock.withLock { browsers.remove(entry.key) }
                    val reason = failure(error, unavailable()).error.takeIf { entry.automatic }
                    finish(entry, browserClosed(entry.key, null, lost = true, reason))
                    release(entry)
                }
            }
    }

    private fun closeInSolver(entry: Entry) {
        val process =
            lock.withLock {
                if (entry.closing) return
                entry.closing = true
                entry.slot?.process
            }
        closeConnections(entry)
        if (process == null) {
            lock.withLock { browsers.remove(entry.key) }
            finish(entry, browserClosed(entry.key, null, lost = true))
            release(entry)
            return
        }
        process
            .request(
                "close-browser",
                buildJsonObject {
                    put("browser", entry.key)
                    put("collectCookies", false)
                },
            ).orTimeout(CLOSE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
            .whenComplete { data, error ->
                lock.withLock { browsers.remove(entry.key) }
                finish(entry, browserClosed(entry.key, data?.get("delivery")?.takeIf { it is JsonPrimitive }, lost = error != null))
                release(entry)
            }
    }

    private fun expire() {
        val now = clock()
        val expired =
            lock.withLock {
                waiting
                    .filter { it.kind in EXPIRING && it.deadline != null && it.deadline <= now }
                    .onEach {
                        waiting.remove(it)
                        if (it.kind == Kind.BROWSER) browsers.remove(it.key)
                        it.phase = Phase.DONE
                    }
            }
        expired.forEach { entry ->
            when (entry.kind) {
                Kind.BROWSER -> finish(entry, browserClosed(entry.key, null, lost = true, timedOut().error))
                else -> fail(entry, timedOut())
            }
        }
    }

    /** Frees the slot [entry] held (the process stays for the next grant) and grants the next waiting entries. */
    private fun release(entry: Entry) {
        lock.withLock {
            val slot = entry.slot
            if (slot != null && slot.entry === entry) {
                slot.entry = null
                slot.idleSince = clock()
            }
            entry.phase = Phase.DONE
        }
        dispatch()
    }

    // Answers to the runner.

    private fun fail(
        entry: Entry,
        failure: SolverFailure,
    ) = finish(entry, failed(entry, failure))

    private fun failed(
        entry: Entry,
        failure: SolverFailure,
    ): JsonObject {
        val deadline = entry.deadline
        val error = if (entry.interactive && deadline != null && clock() >= deadline) timedOut().error else failure.error
        return buildJsonObject {
            put("t", "solver-failed")
            put("request", entry.key)
            put("error", error)
        }
    }

    /** The final answer for [entry]: sent once, never to an ended generation. */
    private fun finish(
        entry: Entry,
        header: JsonObject,
    ) {
        if (!entry.answered.compareAndSet(false, true)) return
        lock.withLock { if (entry.kind == Kind.SOLVE) solves.remove(solveKey(entry.generation, entry.key)) }
        write(entry.generation, entry.reply, header)
    }

    /** An intermediate message for [entry] (browser opened, observation). */
    private fun send(
        entry: Entry,
        header: JsonObject,
    ) {
        if (entry.answered.get()) return
        write(entry.generation, entry.reply, header)
    }

    private fun write(
        generation: Long,
        reply: (JsonObject) -> Unit,
        header: JsonObject,
    ) {
        try {
            toRunner.execute {
                if (lock.withLock { generation in endedGenerations }) return@execute
                try {
                    reply(header)
                } catch (_: RuntimeException) {
                    // The generation is ending; it no longer reads answers.
                }
            }
        } catch (_: RejectedExecutionException) {
            // Closing.
        }
    }

    private fun closeConnections(entry: Entry) {
        val connections =
            lock.withLock {
                entry.connections.toList().also { entry.connections.clear() }
            }
        connections.forEach { runCatching { it.close() } }
    }

    private fun welcome(
        level: String,
        config: SolverProcessSettings,
    ) = buildJsonObject {
        put("t", "welcome")
        put("level", level)
        putJsonObject("settings") {
            config.flareSolverrUrl?.let { put("flareSolverrUrl", it) }
            put("flareSolverrTimeoutMs", config.flareSolverrTimeout.toMillis())
        }
    }

    /** [error] (level 1.2, automatic browsers only) says why the browser never opened. */
    private fun browserClosed(
        browser: String,
        delivery: JsonElement?,
        lost: Boolean,
        error: JsonObject? = null,
    ) = buildJsonObject {
        put("t", "browser-closed")
        put("browser", browser)
        put("delivery", delivery ?: JsonNull)
        put("lost", lost)
        error?.let { put("error", it) }
    }

    private fun browserError(
        call: String,
        error: JsonObject,
    ) = buildJsonObject {
        put("t", "browser-error")
        put("call", call)
        put("error", error)
    }

    private fun failure(
        error: Throwable?,
        timeout: SolverFailure,
    ): SolverFailure {
        val cause = if (error is CompletionException) error.cause else error
        return when (cause) {
            is SolverFailure -> cause
            is TimeoutException -> timeout
            else -> unavailable()
        }
    }

    private fun schedule(
        delay: Long,
        task: () -> Unit,
    ): ScheduledFuture<*>? =
        try {
            timer.schedule({ runCatching(task) }, delay, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            null
        }

    private fun execute(task: () -> Unit) {
        try {
            io.execute {
                try {
                    task()
                } catch (failure: RuntimeException) {
                    logger.warn("Solver bridge task failed error={}", failure.javaClass.simpleName)
                }
            }
        } catch (_: RejectedExecutionException) {
            // Closing.
        }
    }

    private fun solveKey(
        generation: Long,
        request: String,
    ) = "$generation/$request"

    private fun text(
        header: JsonObject,
        name: String,
    ): String = (header[name] as JsonPrimitive).content

    private fun unavailable() = SolverFailure.of(SolverFailure.UNAVAILABLE, "Challenge solver is unavailable")

    private fun timedOut() = SolverFailure.of(SolverFailure.TIMEOUT, "Challenge resolution timed out")

    companion object {
        /** Extra argument that starts the solver entry point with the runner's launch command. */
        const val SOLVER_ARGUMENT = "solver"
        private const val MIN_TIMEOUT_MILLIS = 1_000L

        /** Entries whose interactive wait ends at their deadline: resolutions and automatic browsers. */
        private val EXPIRING = setOf(Kind.SOLVE, Kind.BROWSER)
        private const val MAX_TIMEOUT_MILLIS = 600_000L
        private const val GRACE_MILLIS = 5_000L
        private const val MAX_ENDED_GENERATIONS = 64
        private val OPEN_TIMEOUT: Duration = Duration.ofSeconds(90)
        private val CALL_TIMEOUT: Duration = Duration.ofSeconds(120)
        private val CLOSE_TIMEOUT: Duration = Duration.ofSeconds(30)

        /** A probe asks FlareSolverr or launches Chromium once, after its solver process starts. */
        private val PROBE_TIMEOUT: Duration = Duration.ofSeconds(120)

        /** Probes belong to no runner generation, so the end of one never drops them. */
        private const val PROBE_GENERATION = -1L
        private val UNSAFE = Regex("[^A-Za-z0-9_-]")
        private val logger = LoggerFactory.getLogger(ProcessSolverBridge::class.java)
    }
}
