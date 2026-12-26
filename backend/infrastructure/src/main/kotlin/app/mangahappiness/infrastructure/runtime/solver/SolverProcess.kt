package app.mangahappiness.infrastructure.runtime.solver

import app.mangahappiness.infrastructure.runtime.channel.ProcessChannel
import app.mangahappiness.infrastructure.runtime.channel.ProcessChannelEndReason
import app.mangahappiness.infrastructure.runtime.channel.ProcessChannelException
import app.mangahappiness.infrastructure.runtime.channel.ProcessChannelListener
import app.mangahappiness.infrastructure.runtime.channel.ProcessContract
import app.mangahappiness.infrastructure.runtime.channel.ProcessContractViolation
import app.mangahappiness.infrastructure.runtime.channel.ProcessFrames
import app.mangahappiness.infrastructure.runtime.channel.ProcessMessage
import app.mangahappiness.infrastructure.runtime.channel.ProcessRole
import app.mangahappiness.infrastructure.runtime.process.RunnerProcess
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicLong

/**
 * One solver process (one slot of the solver queue) and its stdio channel with role `solver`:
 * `hello` → `welcome` → `ready`, heartbeats, `request`/`reply`/`error` by `rid`, and the browser
 * events it reports. Writes go through a single sender thread so callers never block on the
 * child's stdin; reader-thread callbacks only complete futures and hand events to [listener].
 * Cookie values never cross this channel: seeds and results are one-use delivery file names.
 */
class SolverProcess internal constructor(
    val id: Long,
    private val process: RunnerProcess,
    private val contract: ProcessContract,
    private val welcome: (level: String) -> JsonObject,
    private val listener: SolverProcessListener,
    private val clock: () -> Long = System::currentTimeMillis,
) : ProcessChannelListener {
    private val sender: ExecutorService =
        Executors.newSingleThreadExecutor { Thread(it, "solver-$id-control").apply { isDaemon = true } }
    private val requests = ConcurrentHashMap<Long, CompletableFuture<JsonObject>>()
    private val nextRequest = AtomicLong()

    @Volatile private var level: String? = null

    /** The contract level agreed in the handshake, once it completed. */
    val agreedLevel: String? get() = level

    /** Completes with the agreed level on `ready`, or fails when the handshake cannot finish. */
    val handshake: CompletableFuture<String> = CompletableFuture()

    @Volatile var lastHeartbeat: Long = clock()
        private set

    val channel: ProcessChannel =
        ProcessChannel(contract, ProcessRole.SOLVER, "solver-$id", process.stdout, process.stdin, process.stderr, this)

    val isOpen: Boolean get() = channel.isOpen

    fun start() {
        channel.start()
    }

    /** The underlying process, for exit checks. */
    fun process(): RunnerProcess = process

    /**
     * Sends a `request` of kind [of] with [fields]; the future completes with the reply `data` or
     * fails with a [SolverFailure] (the solver's error, or `CHALLENGE_SOLVER_UNAVAILABLE` when the
     * process ends first).
     */
    fun request(
        of: String,
        fields: JsonObject,
    ): CompletableFuture<JsonObject> {
        require(of in REQUEST_KINDS) { "Undeclared solver request kind" }
        val rid = nextRequest.incrementAndGet()
        val answer = CompletableFuture<JsonObject>()
        requests[rid] = answer
        answer.whenComplete { _, _ -> requests.remove(rid) }
        if (!isOpen) {
            answer.completeExceptionally(unavailable())
            return answer
        }
        val header = JsonObject(mapOf("t" to JsonPrimitive("request"), "rid" to JsonPrimitive(rid), "of" to JsonPrimitive(of)) + fields)
        submit {
            try {
                write(header)
            } catch (_: SolverFailure) {
                answer.completeExceptionally(unavailable())
            }
        }
        return answer
    }

    /** Relays a `browser-decision` header unchanged. */
    fun decide(header: JsonObject) = submit { runCatching { write(header) } }

    /** Ends stdin: the solver closes its browsers and exits. */
    fun close() {
        channel.close()
    }

    /** Stops the process in order (end of stdin, wait up to [timeout]), then kills it. */
    fun stop(timeout: Duration) {
        close()
        if (!process.waitFor(timeout)) kill()
    }

    fun kill() {
        process.destroyForcibly()
        channel.close()
    }

    override fun onMessage(message: ProcessMessage) {
        val header = message.header
        when (message.type) {
            "hello" -> {
                hello(header)
            }

            "ready" -> {
                level?.let { handshake.complete(it) }
            }

            "heartbeat" -> {
                lastHeartbeat = clock()
            }

            "reply" -> {
                requests[rid(header)]?.complete(header["data"] as? JsonObject ?: JsonObject(emptyMap()))
            }

            "error" -> {
                requests[rid(header)]?.completeExceptionally(SolverFailure(header["error"] as JsonObject))
            }

            "browser-observation" -> {
                listener.observation(this, header)
            }

            "browser-lost" -> {
                listener.browserLost(this, (header["browser"] as JsonPrimitive).content)
            }

            else -> {}
        }
    }

    override fun onViolation(
        type: String,
        violations: List<ProcessContractViolation>,
    ) {
        // A message outside the contract cannot be correlated: the process ends and its work fails.
        handshake.completeExceptionally(unavailable())
        submit { close() }
    }

    override fun onEnd(reason: ProcessChannelEndReason) {
        handshake.completeExceptionally(unavailable())
        requests.values.toList().forEach { it.completeExceptionally(unavailable()) }
        sender.shutdown()
        try {
            listener.ended(this)
        } catch (failure: RuntimeException) {
            logger.warn("Solver end handling failed solver={} error={}", id, failure.javaClass.simpleName)
        }
    }

    private fun hello(header: JsonObject) {
        if (level != null) return
        val offered = (header["contract"] as JsonArray).map { (it as JsonPrimitive).content }.toSet()
        val agreed = contract.levels.filter { it in offered }.maxByOrNull(::version)
        if (agreed == null) {
            handshake.completeExceptionally(SolverFailure.of(INCOMPATIBLE_VERSION, "Solver contract is incompatible", false))
            submit { close() }
            return
        }
        submit {
            try {
                channel.agree(agreed)
                level = agreed
                write(welcome(agreed))
            } catch (_: SolverFailure) {
                handshake.completeExceptionally(unavailable())
                close()
            }
        }
    }

    private fun write(header: JsonObject) {
        if (ProcessFrames.type(header) !in SENT_TYPES) throw unavailable()
        try {
            channel.send(header)
        } catch (_: ProcessChannelException) {
            throw unavailable()
        }
    }

    private fun submit(task: () -> Unit) {
        try {
            sender.execute {
                try {
                    task()
                } catch (failure: RuntimeException) {
                    logger.warn("Solver control task failed solver={} error={}", id, failure.javaClass.simpleName)
                }
            }
        } catch (_: RejectedExecutionException) {
            // The process ended; nothing is written to it anymore.
        }
    }

    private fun rid(header: JsonObject): Long? = (header["rid"] as? JsonPrimitive)?.longOrNull

    private fun unavailable() = SolverFailure.of(SolverFailure.UNAVAILABLE, "Challenge solver is unavailable")

    companion object {
        const val INCOMPATIBLE_VERSION = "INCOMPATIBLE_VERSION"

        /** Solver → backend message types handled here; the coverage test compares them with the contract. */
        val HANDLED_TYPES = setOf("hello", "ready", "heartbeat", "reply", "error", "browser-observation", "browser-lost")

        /** Backend → solver message types written here. */
        val SENT_TYPES = setOf("welcome", "request", "browser-decision")

        /** Request kinds sent to the solver. */
        val REQUEST_KINDS = setOf("solve", "deliver-page", "open-browser", "close-browser", "browser")

        private val logger = LoggerFactory.getLogger(SolverProcess::class.java)

        private fun version(level: String): Long = level.split('.').fold(0L) { total, part -> total * 100_000 + (part.toLongOrNull() ?: 0) }
    }
}
