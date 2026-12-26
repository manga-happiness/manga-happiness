package app.mangahappiness.infrastructure.runtime.process

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.infrastructure.runtime.channel.ContractLevels
import app.mangahappiness.infrastructure.runtime.channel.ProcessChannel
import app.mangahappiness.infrastructure.runtime.channel.ProcessChannelEndReason
import app.mangahappiness.infrastructure.runtime.channel.ProcessChannelException
import app.mangahappiness.infrastructure.runtime.channel.ProcessChannelListener
import app.mangahappiness.infrastructure.runtime.channel.ProcessContract
import app.mangahappiness.infrastructure.runtime.channel.ProcessContractViolation
import app.mangahappiness.infrastructure.runtime.channel.ProcessFrames
import app.mangahappiness.infrastructure.runtime.channel.ProcessMessage
import app.mangahappiness.infrastructure.runtime.channel.ProcessRole
import app.mangahappiness.infrastructure.runtime.client.RunnerControl
import app.mangahappiness.infrastructure.runtime.client.RunnerOperations
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * One generation of the runner: its process, its stdio channel and everything that lives only as
 * long as they do (handshake, heartbeat, loaded revisions, pending requests, session and
 * intervention snapshots). Operation state goes to the shared [RunnerOperations]. Reader-thread
 * callbacks never block: messages the backend answers are written from [control], a single
 * sender thread of this generation.
 */
class RunnerConnection internal constructor(
    val generation: Long,
    private val process: RunnerProcess,
    private val contract: ProcessContract,
    private val operations: RunnerOperations,
    private val solver: SolverBridge,
    private val welcome: (String) -> JsonObject,
    private val clock: () -> Long,
    private val ended: (RunnerConnection, ProcessChannelEndReason, String?) -> Unit,
) : ProcessChannelListener,
    RunnerControl {
    private val sender: ExecutorService =
        Executors.newSingleThreadExecutor { Thread(it, "runner-g$generation-control").apply { isDaemon = true } }
    private val requests = ConcurrentHashMap<Long, CompletableFuture<JsonElement>>()
    private val nextRequest = AtomicLong()
    private val loaded = ConcurrentHashMap<String, String>()
    private val loading = ConcurrentHashMap<String, Any>()
    private val sessions = ConcurrentHashMap<String, JsonObject>()
    private val interventions = ConcurrentHashMap<String, JsonObject>()

    /** Completes with the agreed contract level on `ready`, or with the failure code of the handshake. */
    val handshake: CompletableFuture<String> = CompletableFuture()

    /** The version the runner announced in its `hello`; null before it. */
    @Volatile var runnerVersion: String? = null
        private set

    @Volatile var sdkVersion: String? = null
        private set

    /** Startup time of this generation (epoch milliseconds). */
    val startedAt: Long = clock()

    @Volatile var lastHeartbeat: Long = clock()
        private set

    @Volatile var heartbeatRss: Long? = null
        private set

    /** Contract failure that ended (or will end) this generation, if any. */
    @Volatile var failure: String? = null
        private set

    @Volatile private var level: String? = null

    /** The contract level agreed in the handshake; the handshake level before it. */
    val agreedLevel: String get() = level ?: ProcessContract.HANDSHAKE_LEVEL

    val channel: ProcessChannel =
        ProcessChannel(contract, ProcessRole.RUNNER, "runner-g$generation", process.stdout, process.stdin, process.stderr, this)

    val isOpen: Boolean get() = channel.isOpen

    fun start() {
        channel.start()
    }

    /** Resident memory: `/proc` when available, otherwise the last heartbeat value. */
    fun residentBytes(): Long? = process.residentBytes() ?: heartbeatRss

    /** Interventions of this generation that are still open. */
    fun openInterventions(): Int = interventions.values.count { (it["state"] as? JsonPrimitive)?.content in OPEN_INTERVENTION_STATES }

    fun sessions(): List<JsonObject> = sessions.values.toList()

    fun interventions(): List<JsonObject> = interventions.values.toList()

    /** Sends one validated message from the calling thread (which may block while the runner is not reading). */
    fun send(header: JsonObject) {
        // Only message types this client is written to send ever reach the channel.
        if (ProcessFrames.type(header) !in sentTypes(level)) throw SourceFailure(RUNNER_CONTRACT_VIOLATION)
        try {
            channel.send(header)
        } catch (failure: ProcessChannelException) {
            throw SourceFailure(failure.code, failure.retryable)
        }
    }

    /**
     * Sends a `request` of kind [of] with [fields] and waits up to [timeout] for its `reply` data;
     * an `error` answer becomes a [SourceFailure] with the runner's code.
     */
    fun request(
        of: String,
        fields: JsonObject,
        timeout: Duration,
    ): JsonElement {
        if (of !in REQUEST_KINDS) throw SourceFailure(RUNNER_CONTRACT_VIOLATION)
        val rid = nextRequest.incrementAndGet()
        val answer = CompletableFuture<JsonElement>()
        requests[rid] = answer
        try {
            if (!isOpen) throw SourceFailure(RunnerOperations.RUNTIME_UNAVAILABLE, true)
            send(
                JsonObject(
                    mapOf("t" to JsonPrimitive("request"), "rid" to JsonPrimitive(rid), "of" to JsonPrimitive(of)) + fields,
                ),
            )
            return answer.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (failure: ExecutionException) {
            throw failure.cause as? SourceFailure ?: SourceFailure(RunnerOperations.RUNTIME_UNAVAILABLE, true)
        } catch (_: TimeoutException) {
            throw SourceFailure("TIMEOUT", true)
        } finally {
            requests.remove(rid)
        }
    }

    /** Loads [key] (`revision`/`hash`) of [sourceId] once per generation through [load]. */
    fun ensureLoaded(
        sourceId: String,
        key: String,
        load: () -> Unit,
    ) {
        if (loaded[sourceId] == key) return
        synchronized(loading.computeIfAbsent(sourceId) { Any() }) {
            if (loaded[sourceId] == key) return
            load()
            loaded[sourceId] = key
        }
    }

    /** Forgets that [sourceId] is loaded (after a revocation). */
    fun forget(sourceId: String) {
        loaded.remove(sourceId)
    }

    override fun pause(operationId: String) = queue(flow("pause", operationId))

    override fun resume(operationId: String) = queue(flow("resume", operationId))

    override fun cancel(operationId: String) = queue(flow("cancel", operationId))

    fun cancelIntervention(id: String): Boolean {
        val intervention = interventions[id] ?: return true
        if ((intervention["state"] as? JsonPrimitive)?.content !in OPEN_INTERVENTION_STATES) return true
        if (!supportsInterventionCancellation(level)) return false
        queue(
            buildJsonObject {
                put("t", CANCEL_INTERVENTION)
                put("interventionId", id)
            },
        )
        return true
    }

    /** Ends the channel; the process sees the end of its stdin and exits. */
    fun close() {
        channel.close()
    }

    /** Kills the process at once. */
    fun kill() {
        process.destroyForcibly()
    }

    internal fun process(): RunnerProcess = process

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
                heartbeatRss = (header["rss"] as? JsonPrimitive)?.longOrNull
            }

            "operation" -> {
                operations.update(generation, header["operation"] as JsonObject)
            }

            ProcessFrames.CHUNK -> {
                operations.chunk(generation, text(header, "op"), checkNotNull(message.payload))
            }

            "stream-end" -> {
                operations.streamEnd(generation, text(header, "op"))
            }

            "session" -> {
                (header["session"] as JsonObject).let { sessions[text(it, "id")] = it }
            }

            "intervention" -> {
                (header["intervention"] as JsonObject).let { interventions[text(it, "id")] = it }
            }

            "reply" -> {
                requests[(header["rid"] as JsonPrimitive).longOrNull]?.complete(header["data"] as JsonElement)
            }

            "error" -> {
                val error = header["error"] as JsonObject
                requests[(header["rid"] as JsonPrimitive).longOrNull]?.completeExceptionally(
                    SourceFailure(
                        text(error, "code"),
                        (error["retryable"] as? JsonPrimitive)?.booleanOrNull ?: false,
                        httpStatus = (error["httpStatus"] as? JsonPrimitive)?.longOrNull?.toInt(),
                        pausedUntil = (error["pausedUntil"] as? JsonPrimitive)?.longOrNull,
                    ),
                )
            }

            in SolverBridge.TYPES -> {
                submit { solver.onMessage(generation, message) { reply -> send(reply) } }
            }

            // The channel delivers only types the agreed level declares; see [handledTypes].
            else -> {}
        }
    }

    override fun onViolation(
        type: String,
        violations: List<ProcessContractViolation>,
    ) {
        // A message outside the agreed contract cannot be correlated or used: the generation ends
        // and its work fails with the contract code instead of waiting for an answer that never comes.
        failure = RUNNER_CONTRACT_VIOLATION
        handshake.completeExceptionally(SourceFailure(RUNNER_CONTRACT_VIOLATION))
        submit { close() }
    }

    override fun onEnd(reason: ProcessChannelEndReason) {
        val code = failure
        handshake.completeExceptionally(SourceFailure(code ?: RunnerOperations.RUNTIME_UNAVAILABLE, code == null))
        val error = SourceFailure(code ?: RunnerOperations.RUNTIME_UNAVAILABLE, code == null)
        requests.values.forEach { it.completeExceptionally(error) }
        sender.shutdown()
        ended(this, reason, code)
    }

    private fun hello(header: JsonObject) {
        if (level != null) return
        runnerVersion = (header["version"] as? JsonPrimitive)?.content
        sdkVersion = (header["sdkVersion"] as? JsonPrimitive)?.content
        val offered = (header["contract"] as JsonArray).map { (it as JsonPrimitive).content }.toSet()
        val agreed = contract.levels.filter { it in offered }.maxByOrNull(::version)
        if (agreed == null) {
            failure = INCOMPATIBLE_VERSION
            handshake.completeExceptionally(SourceFailure(INCOMPATIBLE_VERSION))
            submit { close() }
            return
        }
        submit {
            try {
                channel.agree(agreed)
                level = agreed
                send(welcome(agreed))
            } catch (_: SourceFailure) {
                failure = RUNNER_CONTRACT_VIOLATION
                handshake.completeExceptionally(SourceFailure(RUNNER_CONTRACT_VIOLATION))
                close()
            }
        }
    }

    private fun flow(
        type: String,
        operationId: String,
    ) = buildJsonObject {
        put("t", type)
        put("op", operationId)
    }

    /** Writes [header] from the sender thread; failures only mean the generation is ending. */
    private fun queue(header: JsonObject) = submit { runCatching { send(header) } }

    private fun submit(task: () -> Unit) {
        try {
            sender.execute {
                try {
                    task()
                } catch (failure: RuntimeException) {
                    logger.warn("Runner control task failed generation={} error={}", generation, failure.javaClass.simpleName)
                }
            }
        } catch (_: RejectedExecutionException) {
            // The generation ended; nothing is sent to it anymore.
        }
    }

    private fun text(
        value: JsonObject,
        key: String,
    ): String = (value[key] as JsonPrimitive).content

    companion object {
        const val RUNNER_CONTRACT_VIOLATION = "RUNNER_CONTRACT_VIOLATION"
        const val INCOMPATIBLE_VERSION = "INCOMPATIBLE_VERSION"

        /** Runner → backend message types this client handles at every level, the solver bridge's included. */
        private val HANDLED_TYPES =
            setOf(
                "hello",
                "ready",
                "heartbeat",
                "operation",
                ProcessFrames.CHUNK,
                "stream-end",
                "session",
                "intervention",
                "reply",
                "error",
            ) + SolverBridge.TYPES

        /** Backend → runner message types this client sends at every level (the solver bridge replies included). */
        private val SENT_TYPES =
            setOf(
                "welcome",
                "submit",
                "cancel",
                "pause",
                "resume",
                "request",
                "solver-granted",
                "solver-failed",
                "browser-opened",
                "browser-result",
                "browser-error",
                "browser-observation",
                "browser-closed",
            )

        /** Request kinds this client sends. */
        val REQUEST_KINDS =
            setOf(
                "preferences",
                "save-preferences",
                "configure-session",
                "retry-session",
                "retry-source",
                "load-revision",
                "revoke-revision",
                "usage",
                "configure",
                "configure-network",
            )

        val OPEN_INTERVENTION_STATES = setOf("AUTO_SOLVING", "WAITING_FOR_BROWSER", "WAITING_FOR_HUMAN", "VALIDATING")
        private val logger = LoggerFactory.getLogger(RunnerConnection::class.java)

        private const val CANCEL_INTERVENTION = "cancel-intervention"

        private fun supportsInterventionCancellation(level: String?): Boolean = level != null && version(level) >= version("1.1")

        private fun deliversPages(level: String?): Boolean = level != null && version(level) >= version(ContractLevels.LEVEL_1_4)

        /** Message types a level added, on top of the ones every level has; the coverage test compares both with the contract. */
        internal fun sentTypes(level: String?): Set<String> =
            SENT_TYPES +
                listOfNotNull(
                    CANCEL_INTERVENTION.takeIf { supportsInterventionCancellation(level) },
                    "page-ready".takeIf { deliversPages(level) },
                )

        internal fun handledTypes(level: String?): Set<String> = if (deliversPages(level)) HANDLED_TYPES else HANDLED_TYPES - "need-page"

        private fun version(level: String): Long = level.split('.').fold(0L) { total, part -> total * 100_000 + (part.toLongOrNull() ?: 0) }
    }
}
