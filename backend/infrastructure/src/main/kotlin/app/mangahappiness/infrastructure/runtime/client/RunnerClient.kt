package app.mangahappiness.infrastructure.runtime.client

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.domain.services.SourceLifecycleBusinessService
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.runtime.channel.ContractLevels
import app.mangahappiness.infrastructure.runtime.channel.ProcessChannel
import app.mangahappiness.infrastructure.runtime.channel.ProcessContract
import app.mangahappiness.infrastructure.runtime.channel.ProcessDirection
import app.mangahappiness.infrastructure.runtime.channel.ProcessFrames
import app.mangahappiness.infrastructure.runtime.channel.ProcessRole
import app.mangahappiness.infrastructure.runtime.process.RunnerConnection
import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisor
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.time.Duration

/**
 * Channel-based client of the runner used by the runtime adapters. It starts the runner on demand
 * through the [supervisor], loads each source revision once per generation before its first
 * operation (from [revisions], with the saved [preferences]) and reads operation state from the
 * pushed mirror in [operations]. Every message is validated by the channel before it is written.
 */
class RunnerClient(
    private val supervisor: RunnerSupervisor,
    private val operations: RunnerOperations,
    private val revisions: (sourceId: String, revision: String) -> RunnerRevision?,
    private val preferences: (sourceId: String) -> Map<String, Any?> = { emptyMap() },
    private val loadTimeout: Duration = DEFAULT_LOAD_TIMEOUT,
    private val requestTimeout: Duration = DEFAULT_REQUEST_TIMEOUT,
    private val contract: ProcessContract = ProcessContract.bundled,
) {
    /**
     * Submits one operation, loading its revision first. Re-sending an identity already known in
     * the running generation sends it again (the runner answers with the known state) without a
     * second record.
     */
    fun submit(
        operationId: String,
        sourceId: String,
        sourceRevision: String,
        method: String,
        input: JsonElement,
        wait: RunnerWait,
        timeout: Duration? = null,
        sessionId: String? = null,
        sessionGeneration: Long? = null,
    ) = submit(operationId, sourceId, sourceRevision, method, { input }, wait, timeout, sessionId, sessionGeneration)

    /**
     * Submits one operation whose [input] depends on the contract level agreed with the running
     * generation, for fields that only a later level declares.
     */
    fun submit(
        operationId: String,
        sourceId: String,
        sourceRevision: String,
        method: String,
        input: (level: String) -> JsonElement,
        wait: RunnerWait,
        timeout: Duration? = null,
        sessionId: String? = null,
        sessionGeneration: Long? = null,
    ) {
        val command = { level: String ->
            buildJsonObject {
                put("t", "submit")
                put("operationId", operationId)
                put("sourceId", sourceId)
                put("sourceRevision", sourceRevision)
                put("method", method)
                put("input", ContractLevels.input(input(level), level))
                put("wait", wait.wire)
                timeout?.let { put("timeoutMs", it.toMillis()) }
                sessionId?.let { put("sessionId", it) }
                sessionGeneration?.let { put("generation", it) }
            }
        }
        // A command outside the contract fails before the runner is even started; the channel
        // validates it again by the agreed level when it is written.
        checked(command(contract.newest))
        val connection = supervisor.ready()
        // An older runner release has no such method: nothing is sent and the caller gets a typed failure.
        if (!ContractLevels.declaresMethod(connection.agreedLevel, method)) throw SourceFailure(METHOD_UNAVAILABLE)
        load(connection, sourceId, sourceRevision)
        operations.register(operationId, connection.generation, wait, method, sourceId, sourceRevision, connection)
        try {
            connection.send(command(connection.agreedLevel))
        } catch (failure: SourceFailure) {
            operations.forget(operationId)
            throw failure
        }
    }

    /** Last pushed snapshot of an operation, or null when this process never sent it (or forgot it). */
    fun operation(id: String): JsonObject? = operations.snapshot(id)

    /** Waits up to [timeout] for [done] (or a terminal state); returns the last snapshot. */
    fun await(
        id: String,
        timeout: Duration,
        done: (JsonObject) -> Boolean,
    ): JsonObject? = operations.await(id, timeout, done)

    /** Submits and waits on the same thread so cancellation follows any submission to the runner. */
    fun submitAndAwait(
        id: String,
        timeout: Duration,
        done: (JsonObject) -> Boolean,
        submit: () -> Unit,
    ): JsonObject? {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        try {
            submit()
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            return await(id, timeout, done)
        } catch (failure: InterruptedException) {
            runCatching { cancel(id) }
            throw failure
        }
    }

    /** The image of an operation, handed to its single consumer. */
    fun image(
        id: String,
        timeout: Duration = DEFAULT_IMAGE_TIMEOUT,
    ): SourceImage = operations.image(id, timeout)

    /** Cancels an operation in its generation (fire-and-forget) and drops its unread bytes; never starts the runner. */
    fun cancel(id: String) {
        operations.requestCancellation(id)
        operations.discard(id)
    }

    /** A request that needs the runner (starting it) and, when [revision] is given, that revision loaded. */
    fun request(
        of: String,
        fields: JsonObject,
        revision: Pair<String, String>? = null,
        timeout: Duration = requestTimeout,
    ): JsonElement {
        checked(JsonObject(mapOf("t" to JsonPrimitive("request"), "rid" to JsonPrimitive(1), "of" to JsonPrimitive(of)) + fields))
        val connection = supervisor.ready()
        revision?.let { (sourceId, sourceRevision) -> load(connection, sourceId, sourceRevision) }
        return connection.request(of, fields, timeout)
    }

    /** The running generation, if any; never starts the runner. */
    fun running(): RunnerConnection? = supervisor.current()

    /** Validates an outgoing message before anything starts; the log names only its type and pointer/keyword pairs. */
    private fun checked(header: JsonObject) {
        val violations = contract.validate(contract.newest, ProcessRole.RUNNER, ProcessDirection.DOWN, header)
        if (violations.isEmpty()) return
        val pairs = violations.take(MAX_VIOLATIONS).joinToString(",") { "${it.pointer.ifEmpty { "/" }}:${it.keyword}" }
        logger.warn(
            "Runner contract violation direction=outgoing role=runner type={} violations=[{}]",
            ProcessChannel.typeLabel(ProcessFrames.type(header)),
            pairs,
        )
        throw SourceFailure(RUNNER_CONTRACT_VIOLATION)
    }

    private fun load(
        connection: RunnerConnection,
        sourceId: String,
        revision: String,
    ) {
        val target = revisions(sourceId, revision) ?: throw SourceFailure("SOURCE_UNAVAILABLE")
        val minimumSdk = (target.manifest["minimumSdk"] as? JsonPrimitive)?.content
        if (!SourceLifecycleBusinessService.supportsSdk(minimumSdk, connection.sdkVersion)) {
            throw SourceFailure(SourceLifecycleBusinessService.SOURCE_NEEDS_NEWER_APP)
        }
        supervisor.configureNetwork(connection)
        connection.ensureLoaded(sourceId, target.key) {
            val saved = preferences(sourceId)
            connection.request(
                "load-revision",
                buildJsonObject {
                    put("operationId", "load-${connection.generation}-${target.hash.take(HASH_PREFIX)}")
                    put("sourceId", target.sourceId)
                    put("revision", target.revision)
                    put("hash", target.hash)
                    put("packageVersion", target.packageVersion)
                    put("manifest", ContractLevels.manifest(target.manifest, connection.agreedLevel))
                    if (saved.isNotEmpty()) put("preferences", JsonValues.element(saved))
                },
                loadTimeout,
            )
        }
    }

    companion object {
        val DEFAULT_LOAD_TIMEOUT: Duration = Duration.ofSeconds(120)
        val DEFAULT_REQUEST_TIMEOUT: Duration = Duration.ofSeconds(60)
        val DEFAULT_IMAGE_TIMEOUT: Duration = Duration.ofMinutes(5)
        private const val HASH_PREFIX = 16
        private const val MAX_VIOLATIONS = 5
        private const val RUNNER_CONTRACT_VIOLATION = "RUNNER_CONTRACT_VIOLATION"

        /** The running generation's contract level lacks the method (an older runner release). */
        const val METHOD_UNAVAILABLE = "RUNNER_METHOD_UNAVAILABLE"
        private val logger = LoggerFactory.getLogger(RunnerClient::class.java)

        /** `state` of a snapshot. */
        fun state(snapshot: JsonObject?): String? = (snapshot?.get("state") as? JsonPrimitive)?.content
    }
}
