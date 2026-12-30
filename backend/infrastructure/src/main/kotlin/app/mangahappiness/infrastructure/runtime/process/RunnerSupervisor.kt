package app.mangahappiness.infrastructure.runtime.process

import app.mangahappiness.application.RunnerAdministration
import app.mangahappiness.application.RunnerLeases
import app.mangahappiness.application.RunnerScheduledNeeds
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.application.models.RunnerLeaseKind
import app.mangahappiness.application.models.RunnerProcessStatus
import app.mangahappiness.application.models.RuntimeCompatibility
import app.mangahappiness.application.models.RuntimeCompatibilityState
import app.mangahappiness.domain.models.proxies.NetworkRoute
import app.mangahappiness.infrastructure.runtime.channel.ContractLevels
import app.mangahappiness.infrastructure.runtime.channel.ProcessChannelEndReason
import app.mangahappiness.infrastructure.runtime.channel.ProcessContract
import app.mangahappiness.infrastructure.runtime.channel.ProcessFrames
import app.mangahappiness.infrastructure.runtime.client.RunnerOperations
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Owns the runner process: `STOPPED → STARTING → READY → DRAINING → STOPPED`, with an exponential
 * `BACKOFF` after failures. The runner starts on demand ([ready]), each start being a new
 * generation numbered here; the end of the process or of its channel ends the generation, and
 * [RunnerOperations] fails what was still running in it (no reconciliation).
 *
 * [tick] (every second once [start]ed; tests call it directly with an injected clock) applies:
 * - the heartbeat watchdog: no heartbeat for [RunnerProcessSettings.missedHeartbeats] periods
 *   while operations exist kills the process;
 * - memory recycling: an idle runner above [RunnerProcessSettings.recycleRssBytes] is stopped;
 * - the idle stop: without leases, operations or open interventions for
 *   [RunnerProcessSettings.idlePeriod], the runner stops in order unless [scheduledNeeds] falls
 *   inside that period;
 * - the worker count, sent to the running runner when the setting changes.
 */
class RunnerSupervisor(
    /** Chooses each start's command (bundled runner, active release or development command). */
    private val launch: RunnerLaunchSource,
    private val launcher: RunnerProcessLauncher,
    private val runtimeDirectory: Path,
    private val packagesRoot: Path,
    private val operations: RunnerOperations,
    private val scheduledNeeds: RunnerScheduledNeeds = RunnerScheduledNeeds { null },
    private val solver: SolverBridge = UnavailableSolverBridge(),
    private val settings: () -> RunnerProcessSettings = { RunnerProcessSettings() },
    private val clock: () -> Long = System::currentTimeMillis,
    private val contract: ProcessContract = ProcessContract.bundled,
    private val availableProcessors: () -> Int = { Runtime.getRuntime().availableProcessors() },
    private val host: Map<String, String> = System.getenv(),
    private val sourceRoutes: () -> Map<String, OutboundNetworkRoute> = { emptyMap() },
    /**
     * The User-Agent sessions share with the challenge browser, the Chromium of the image; while null the runner refuses
     * source operations.
     */
    private val userAgent: String? = null,
    /** Sources whose pages a solver may deliver; [pageDeliveryChanged] sends a new set to the running generation. */
    private val pageDeliverySources: () -> Set<String> = { emptySet() },
) : RunnerLeases,
    RunnerAdministration,
    AutoCloseable {
    private val lock = ReentrantLock()
    private val networkLock = ReentrantLock()
    private var networkGeneration: Long? = null
    private var sentRoutes: Map<String, String>? = null
    private val changed = lock.newCondition()
    private val leases = HashMap<Pair<RunnerLeaseKind, String>, Long?>()
    private val background = Executors.newSingleThreadExecutor { Thread(it, "runner-supervisor").apply { isDaemon = true } }
    private var scheduler: ScheduledExecutorService? = null
    private var ticking: ScheduledFuture<*>? = null

    private var current: RunnerConnection? = null
    private var stopping: RunnerConnection? = null
    private var generations = 0L
    private var failures = 0
    private var backoffUntil = 0L
    private var lastFailure: String? = null
    private var activeSdkVersion: String? = null
    private var idleSince = 0L
    private var workersSent = 0
    private var pageDeliverySent: Set<String> = emptySet()
    private var closed = false
    private var watchdog = 0L
    private val starts = HashMap<Long, RunnerStart>()

    @Volatile var state: RunnerSupervisorState = RunnerSupervisorState.STOPPED
        private set

    /** Why the last generation ended, for diagnostics; never operation data. */
    @Volatile var lastEnd: String? = null
        private set

    /** Starts the periodic [tick]. */
    fun start(period: Duration = Duration.ofSeconds(1)) {
        lock.withLock {
            if (scheduler != null || closed) return
            val executor = Executors.newSingleThreadScheduledExecutor { Thread(it, "runner-watchdog").apply { isDaemon = true } }
            scheduler = executor
            ticking =
                executor.scheduleWithFixedDelay(
                    { runCatching { tick() } },
                    period.toMillis(),
                    period.toMillis(),
                    TimeUnit.MILLISECONDS,
                )
        }
    }

    /** The running generation without starting one. */
    fun current(): RunnerConnection? = lock.withLock { current?.takeIf { state == RunnerSupervisorState.READY && it.isOpen } }

    /** SDK of the last ready generation, including when it is stopped for idleness. */
    fun sdkVersion(): String? = lock.withLock { activeSdkVersion }

    /**
     * The ready generation, starting the runner when it is stopped and waiting for its handshake.
     * Fails with the typed code of the last failure while the backoff lasts.
     */
    fun ready(): RunnerConnection {
        val deadline = System.nanoTime() + (settings().handshakeTimeout + settings().stopTimeout).toNanos() * 2
        while (true) {
            val launchNow =
                lock.withLock {
                    check(!closed) { "Runner supervisor closed" }
                    when (state) {
                        RunnerSupervisorState.READY -> {
                            val connection = current
                            if (connection != null && connection.isOpen) return connection
                            false
                        }

                        RunnerSupervisorState.STARTING, RunnerSupervisorState.DRAINING -> {
                            val remaining = deadline - System.nanoTime()
                            if (remaining <= 0) throw SourceFailure(RunnerOperations.RUNTIME_UNAVAILABLE, true)
                            changed.awaitNanos(remaining)
                            false
                        }

                        RunnerSupervisorState.BACKOFF -> {
                            if (clock() < backoffUntil) throw failure()
                            state = RunnerSupervisorState.STARTING
                            true
                        }

                        RunnerSupervisorState.STOPPED -> {
                            state = RunnerSupervisorState.STARTING
                            true
                        }
                    }
                }
            if (launchNow) launchGeneration()
        }
    }

    /**
     * Starts the runner once and waits for its handshake, so the application does not come up
     * without a working runner. Up to [attempts] starts, waiting out each backoff, let a failing
     * release roll back to the previous or bundled runner first. Leaves the generation running
     * (the idle period stops it). Fails with the typed code of the last start.
     */
    fun verifyStartup(
        attempts: Int = STARTUP_ATTEMPTS,
        sleep: (Long) -> Unit = Thread::sleep,
    ) {
        var failure: SourceFailure? = null
        repeat(attempts) {
            try {
                ready()
                return
            } catch (error: SourceFailure) {
                failure = error
                if (error.code in INCOMPATIBLE_CODES || error.code == RunnerIsolation.CODE) throw error
                val wait = lock.withLock { backoffUntil - clock() }
                if (wait > 0) sleep(wait)
            }
        }
        throw failure ?: SourceFailure(RunnerOperations.RUNTIME_UNAVAILABLE, true)
    }

    /** Public compatibility; a stopped runner is neither unavailable nor incompatible. */
    fun compatibility(): RuntimeCompatibility =
        lock.withLock {
            when (state) {
                RunnerSupervisorState.READY, RunnerSupervisorState.DRAINING -> {
                    RuntimeCompatibility(RuntimeCompatibilityState.COMPATIBLE)
                }

                RunnerSupervisorState.STOPPED -> {
                    RuntimeCompatibility(RuntimeCompatibilityState.STOPPED)
                }

                RunnerSupervisorState.STARTING -> {
                    lastFailure?.let(::failed) ?: RuntimeCompatibility(RuntimeCompatibilityState.STOPPED)
                }

                RunnerSupervisorState.BACKOFF -> {
                    failed(lastFailure ?: RunnerOperations.RUNTIME_UNAVAILABLE)
                }
            }
        }

    /** The typed code when the last handshake found another runner version, else null. */
    fun incompatibility(): String? =
        lock.withLock { lastFailure?.takeIf { it in INCOMPATIBLE_CODES && state != RunnerSupervisorState.READY } }

    override fun hold(
        kind: RunnerLeaseKind,
        key: String,
        expiresAt: Long?,
    ) {
        lock.withLock {
            leases[kind to key] = expiresAt
            idleSince = clock()
        }
    }

    override fun release(
        kind: RunnerLeaseKind,
        key: String,
    ) {
        lock.withLock {
            if (leases.remove(kind to key) != null || (kind to key) in leases) idleSince = clock()
        }
    }

    override fun prewarm() {
        val needed =
            lock.withLock {
                !closed &&
                    (state == RunnerSupervisorState.STOPPED || (state == RunnerSupervisorState.BACKOFF && clock() >= backoffUntil))
            }
        if (!needed) return
        try {
            background.execute { runCatching { ready() } }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Closing.
        }
    }

    /** One supervision step; see the class documentation. */
    fun tick() {
        val now = clock()
        val connection =
            lock.withLock {
                leases.entries.removeIf { (_, expiry) -> expiry != null && expiry <= now }
                current?.takeIf { state == RunnerSupervisorState.READY && it.isOpen }
            } ?: return
        val config = settings()
        val active = operations.active(connection.generation) + connection.openInterventions()
        val silent = now - connection.lastHeartbeat
        if (active > 0 && silent > config.heartbeat.toMillis() * config.missedHeartbeats) {
            logger.warn("Runner missed its heartbeat; killing generation={} silentMs={}", connection.generation, silent)
            lock.withLock { watchdog = connection.generation }
            connection.kill()
            connection.close()
            return
        }
        syncSettings(connection, config)
        val idle =
            lock.withLock {
                if (active > 0 || leases.isNotEmpty()) {
                    idleSince = now
                    return
                }
                now - idleSince
            }
        val limit = config.recycleRssBytes
        val resident = if (limit != null) connection.residentBytes() else null
        if (limit != null && resident != null && resident > limit) {
            logger.info("Recycling the idle runner above its memory limit generation={}", connection.generation)
            stop("RECYCLED")
            return
        }
        val period = config.idlePeriod.toMillis()
        if (period == 0L || idle < period) return
        val next = runCatching { scheduledNeeds.nextNeedAt() }.getOrNull()
        if (next != null && next - now <= period) {
            lock.withLock { idleSince = now }
            return
        }
        logger.info("Stopping the idle runner generation={}", connection.generation)
        stop("IDLE")
    }

    /** Stops the running generation in order (end of stdin, wait, then kill); the next need starts another. */
    fun stop(reason: String = "STOPPED") {
        val connection =
            lock.withLock {
                val running = current?.takeIf { state == RunnerSupervisorState.READY } ?: return
                state = RunnerSupervisorState.DRAINING
                stopping = running
                lastEnd = reason
                changed.signalAll()
                running
            }
        connection.close()
        val process = connection.process()
        val timeout = settings().stopTimeout
        if (!process.waitFor(timeout)) {
            process.destroy()
            if (!process.waitFor(Duration.ofSeconds(2))) process.destroyForcibly()
        }
        lock.withLock {
            if (current === connection) {
                current = null
                state = RunnerSupervisorState.STOPPED
            }
            stopping = null
            changed.signalAll()
        }
    }

    /** Ends the current generation (stopping it in order) so the next need starts a new one; returns the operations it interrupted. */
    override fun restart(): Int {
        val interrupted = activeOperations()
        stop("RESTART")
        return interrupted
    }

    override fun activeOperations(): Int = current()?.let { operations.active(it.generation) } ?: 0

    override fun status(): RunnerProcessStatus {
        val (connection, phase, failure) =
            lock.withLock { Triple(current?.takeIf { it.isOpen }, state, lastFailure?.takeIf { state == RunnerSupervisorState.BACKOFF }) }
        val running = connection?.takeIf { phase == RunnerSupervisorState.READY || phase == RunnerSupervisorState.DRAINING }
        return RunnerProcessStatus(
            state = phase.name,
            generation = running?.generation,
            version = running?.runnerVersion,
            release = running?.let { lock.withLock { starts[it.generation] }?.release != null } ?: false,
            residentBytes = running?.residentBytes(),
            activeOperations = running?.let { operations.active(it.generation) } ?: 0,
            lastEnd = lastEnd,
            failure = failure,
            severalSolvers = running?.let(::severalSolvers),
            siteChecks = running?.let { ContractLevels.atLeast(it.agreedLevel, ContractLevels.LEVEL_1_5) },
        )
    }

    /** Whether the running generation tries several solvers and delivers their pages; null while there is none. */
    fun severalSolvers(): Boolean? = current()?.let(::severalSolvers)

    private fun severalSolvers(connection: RunnerConnection): Boolean =
        ContractLevels.atLeast(connection.agreedLevel, ContractLevels.LEVEL_1_4)

    override fun close() {
        lock.withLock {
            closed = true
            ticking?.cancel(false)
            scheduler?.shutdownNow()
        }
        stop("SHUTDOWN")
        lock.withLock { current }?.kill()
        background.shutdownNow()
    }

    private fun launchGeneration() {
        val config = settings()
        val delivering = pageDeliverySources()
        val generation = lock.withLock { ++generations }
        val start =
            try {
                launch.next()
            } catch (failure: RuntimeException) {
                logger.warn("Runner launch could not be chosen: {}", failure.javaClass.simpleName)
                failStart(null, RunnerOperations.RUNTIME_UNAVAILABLE)
                return
            }
        lock.withLock {
            starts.keys.removeIf { it < generation - RETAINED_STARTS }
            starts[generation] = start
        }
        val connection =
            try {
                Files.createDirectories(runtimeDirectory)
                val environment =
                    RunnerEnvironment.build(
                        runtimeDirectory,
                        start.launch.development,
                        host,
                        start = start.environment + (RunnerEnvironment.REPORT_SDK_VERSION to "1"),
                    )
                val process = launcher.start(start.launch.command, environment, runtimeDirectory)
                RunnerConnection(
                    generation,
                    process,
                    contract,
                    operations,
                    solver,
                    welcome = { level -> welcome(level, generation, config, delivering) },
                    clock = clock,
                    ended = ::ended,
                )
            } catch (_: IOException) {
                failStart(null, RunnerOperations.RUNTIME_UNAVAILABLE)
                runCatching { launch.failed(start, null) }
                return
            }
        lock.withLock { current = connection }
        connection.start()
        val code =
            try {
                connection.handshake.get(config.handshakeTimeout.toMillis(), TimeUnit.MILLISECONDS)
                configureNetwork(connection)
                null
            } catch (failure: SourceFailure) {
                failure.code
            } catch (failure: ExecutionException) {
                (failure.cause as? SourceFailure)?.code ?: RunnerOperations.RUNTIME_UNAVAILABLE
            } catch (_: TimeoutException) {
                RunnerOperations.RUNTIME_UNAVAILABLE
            } catch (failure: InterruptedException) {
                failStart(connection, RunnerOperations.RUNTIME_UNAVAILABLE)
                throw failure
            }
        if (code != null) {
            // The launcher's isolation exit code before the handshake is a configuration error, not an outage.
            val isolation = RunnerIsolation.refused(connection.process())
            failStart(connection, if (isolation) RunnerIsolation.CODE else code)
            // A refused isolation is the container's fault, never the release's.
            if (!isolation) runCatching { launch.failed(start, null) }
            return
        }
        lock.withLock {
            if (current !== connection || !connection.isOpen) return
            state = RunnerSupervisorState.READY
            lastFailure = null
            activeSdkVersion = connection.sdkVersion
            idleSince = clock()
            workersSent = config.effectiveWorkers(availableProcessors())
            pageDeliverySent = delivering
            changed.signalAll()
        }
        runCatching { launch.started(start) }
        networkChanged()
        logger.info("Runner generation {} is ready", generation)
    }

    fun networkChanged() {
        val connection = lock.withLock { current.takeIf { state == RunnerSupervisorState.READY } } ?: return
        try {
            configureNetwork(connection)
        } catch (_: SourceFailure) {
            connection.close()
        }
    }

    fun configureNetwork(connection: RunnerConnection) {
        networkLock.withLock {
            val routes = sourceRoutes()
            val ids = routes.mapValues { (_, entry) -> entry.route.routeId }
            if (networkGeneration == connection.generation && sentRoutes == ids) return
            val fields =
                buildJsonObject {
                    putJsonArray("routes") {
                        for ((sourceId, entry) in routes) {
                            add(
                                buildJsonObject {
                                    put("sourceId", sourceId)
                                    put("routeId", entry.route.routeId)
                                    val route = entry.route as? NetworkRoute.Via
                                    if (route != null) {
                                        putJsonObject("proxy") {
                                            put("host", route.endpoint.host)
                                            put("port", route.endpoint.port)
                                            entry.credentials?.let {
                                                put("username", it.username)
                                                put("password", it.password)
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            connection.request("configure-network", fields, settings().handshakeTimeout)
            networkGeneration = connection.generation
            sentRoutes = ids
        }
    }

    private fun welcome(
        level: String,
        generation: Long,
        config: RunnerProcessSettings,
        delivering: Set<String>,
    ) = buildJsonObject {
        put("t", "welcome")
        put("level", level)
        put("generation", generation)
        put("packagesRoot", packagesRoot.toAbsolutePath().normalize().toString())
        put("settings", runnerSettings(level, config, config.effectiveWorkers(availableProcessors()), delivering))
    }

    private fun runnerSettings(
        level: String,
        config: RunnerProcessSettings,
        workers: Int,
        delivering: Set<String>,
    ) = buildJsonObject {
        put("workers", workers)
        put("heartbeatMs", config.heartbeat.toMillis())
        put("maxChunkBytes", ProcessFrames.CHUNK_MAX_BYTES)
        userAgent?.let { put("userAgent", it) }
        if (ContractLevels.atLeast(level, ContractLevels.LEVEL_1_4)) {
            putJsonArray("pageDeliverySources") { delivering.sorted().forEach { add(JsonPrimitive(it)) } }
        }
    }

    /** Sends the sources that accept pages of a solver to the running generation; the next one gets them in its welcome. */
    fun pageDeliveryChanged() {
        val connection = current() ?: return
        syncSettings(connection, settings())
    }

    private fun failStart(
        connection: RunnerConnection?,
        code: String,
    ) {
        connection?.kill()
        connection?.close()
        lock.withLock {
            if (connection != null && current !== connection) return
            current = null
            failures++
            lastFailure = code
            backoffUntil = clock() + backoff()
            state = RunnerSupervisorState.BACKOFF
            changed.signalAll()
        }
        logger.warn("Runner could not start: {}", code)
    }

    /** Called once per generation when its channel ends, from the thread that ended it. */
    private fun ended(
        connection: RunnerConnection,
        reason: ProcessChannelEndReason,
        failure: String?,
    ) {
        operations.endGeneration(connection.generation)
        runCatching { solver.onGenerationEnd(connection.generation) }
        val unexpected =
            lock.withLock {
                if (current !== connection || stopping === connection || state != RunnerSupervisorState.READY) return@withLock false
                current = null
                val lived = clock() - connection.startedAt
                failures = if (lived >= STABLE_MILLIS) 1 else failures + 1
                lastFailure = failure ?: RunnerOperations.RUNTIME_UNAVAILABLE
                backoffUntil = clock() + backoff()
                state = RunnerSupervisorState.BACKOFF
                lastEnd = watchdog.takeIf { it == connection.generation }?.let { "WATCHDOG" } ?: (failure ?: reason.name)
                changed.signalAll()
                true
            }
        if (unexpected) {
            logger.warn("Runner generation {} ended unexpectedly reason={}", connection.generation, lastEnd)
            lock.withLock { starts[connection.generation] }?.let { start ->
                runCatching { launch.failed(start, clock() - connection.startedAt) }
            }
            connection.kill()
        }
    }

    /** Sends the workers and the shared User-Agent to the running generation when either changed. */
    private fun syncSettings(
        connection: RunnerConnection,
        config: RunnerProcessSettings,
    ) {
        val wanted = config.effectiveWorkers(availableProcessors())
        val delivering = pageDeliverySources()
        val unchanged = lock.withLock { wanted == workersSent && delivering == pageDeliverySent }
        if (unchanged) return
        lock.withLock {
            workersSent = wanted
            pageDeliverySent = delivering
        }
        background.execute {
            runCatching {
                connection.request(
                    "configure",
                    buildJsonObject { put("settings", runnerSettings(connection.agreedLevel, config, wanted, delivering)) },
                    Duration.ofSeconds(30),
                )
            }.onFailure {
                lock.withLock {
                    // Sent again at the next check.
                    if (workersSent == wanted) workersSent = 0
                }
            }
        }
    }

    private fun backoff(): Long = minOf(BASE_BACKOFF_MILLIS shl (failures - 1).coerceIn(0, 16), MAX_BACKOFF_MILLIS)

    private fun failure(): SourceFailure {
        val code = lastFailure ?: RunnerOperations.RUNTIME_UNAVAILABLE
        return SourceFailure(code, code !in INCOMPATIBLE_CODES)
    }

    private fun failed(code: String): RuntimeCompatibility =
        if (code in INCOMPATIBLE_CODES) {
            RuntimeCompatibility(RuntimeCompatibilityState.INCOMPATIBLE, code)
        } else {
            RuntimeCompatibility(RuntimeCompatibilityState.UNAVAILABLE, code)
        }

    companion object {
        val INCOMPATIBLE_CODES = setOf(RunnerConnection.INCOMPATIBLE_VERSION, RunnerConnection.RUNNER_CONTRACT_VIOLATION)

        /** Enough starts for a failing release (three failures) to roll back and the next one to start. */
        const val STARTUP_ATTEMPTS = 4
        private const val BASE_BACKOFF_MILLIS = 1_000L
        private const val MAX_BACKOFF_MILLIS = 60_000L
        private const val STABLE_MILLIS = 60_000L
        private const val RETAINED_STARTS = 4L
        private val logger = LoggerFactory.getLogger(RunnerSupervisor::class.java)
    }
}
