package app.mangahappiness.infrastructure.runtime.channel

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Stdio channel to one child process (runner or solver) of one generation. It owns:
 *
 * - one daemon platform thread reading stdout continuously, decoding frames ([ProcessFrames]),
 *   validating each header against the contract by its `t` and dispatching it to [listener]
 *   (which must not block, see [ProcessChannelListener]);
 * - one daemon platform thread draining stderr into structured records of the backend log ([ProcessStderrDrain]), with sanitizing, truncation
 *   and a rate limit, so the child never stalls on a full pipe;
 * - one serialized writer for stdin ([send]), which validates every message before writing.
 *
 * Text outside the frame format, end of stdout and stream failures end the channel exactly once,
 * with a typed [ProcessChannelEndReason]; the reason is logged without any content. A header that
 * violates the contract is reported to the listener and logged as direction, role, message type
 * and pointer/keyword pairs only (rate-limited); it does not end the channel.
 *
 * Headers are validated against [ProcessContract.HANDSHAKE_LEVEL] until the supervisor calls
 * [agree] once with the level chosen in the handshake.
 */
class ProcessChannel(
    private val contract: ProcessContract,
    private val role: ProcessRole,
    private val label: String,
    private val stdout: InputStream,
    private val stdin: OutputStream,
    private val stderr: InputStream,
    private val listener: ProcessChannelListener,
    private val warn: (String) -> Unit = logger::warn,
    private val info: (String) -> Unit = logger::info,
    stderrSink: (ProcessLogEntry) -> Unit = ProcessLogWriter.of(role, label),
) : AutoCloseable {
    private val violationLog = ProcessViolationLog(warn)
    private val drain = ProcessStderrDrain(stderr, stderrSink, contract)
    private val writeLock = Any()
    private val started = AtomicBoolean(false)
    private val ended = AtomicBoolean(false)
    private val agreed = AtomicBoolean(false)

    @Volatile
    private var closing = false

    @Volatile
    private var currentLevel = ProcessContract.HANDSHAKE_LEVEL

    init {
        require(label.matches(LABEL)) { "Invalid channel label" }
    }

    /** Contract level headers are validated against. */
    val level: String get() = currentLevel

    /** Whether the channel has not ended yet. */
    val isOpen: Boolean get() = !ended.get()

    /** Sets the level agreed in the handshake; allowed once, with a level this build declares. */
    fun agree(level: String) {
        require(level in contract.levels) { "Undeclared process contract level" }
        check(agreed.compareAndSet(false, true)) { "Process contract level already agreed" }
        currentLevel = level
    }

    /** Starts the stdout reader and the stderr drain; allowed once. */
    fun start() {
        check(started.compareAndSet(false, true)) { "Channel already started" }
        Thread
            .ofPlatform()
            .daemon(true)
            .name("$label-stderr")
            .start(drain::run)
        Thread
            .ofPlatform()
            .daemon(true)
            .name("$label-stdout")
            .start(::readLoop)
    }

    /**
     * Validates and writes one message. Thread-safe: frames are written whole, one at a time, and
     * the call blocks while the child is not reading stdin. An invalid message is not written and
     * fails with [ProcessChannelException.CONTRACT_VIOLATION]; a write on an ended channel or a
     * failing stream fails with [ProcessChannelException.RUNTIME_UNAVAILABLE] (the latter also ends
     * the channel).
     */
    fun send(
        header: JsonObject,
        payload: ByteArray? = null,
    ) {
        val type = ProcessFrames.type(header)
        val violations =
            contract.validate(currentLevel, role, ProcessDirection.DOWN, header).ifEmpty {
                payloadViolations(type, header, payload)
            }
        if (violations.isNotEmpty()) {
            report(ProcessDirection.DOWN, type, violations)
            throw ProcessChannelException(ProcessChannelException.CONTRACT_VIOLATION, retryable = false)
        }
        val frame =
            try {
                ProcessFrames.encode(header, payload)
            } catch (_: ProcessFrameFormatException) {
                report(ProcessDirection.DOWN, type, listOf(ProcessContractViolation("", "frame")))
                throw ProcessChannelException(ProcessChannelException.CONTRACT_VIOLATION, retryable = false)
            }
        synchronized(writeLock) {
            if (ended.get()) throw unavailable()
            try {
                stdin.write(frame)
                stdin.flush()
            } catch (_: IOException) {
                end(if (closing) ProcessChannelEndReason.CLOSED else ProcessChannelEndReason.STREAM_FAILURE)
                throw unavailable()
            }
        }
    }

    /** Ends the channel ([ProcessChannelEndReason.CLOSED]) and closes all three streams. */
    override fun close() {
        closing = true
        end(ProcessChannelEndReason.CLOSED)
        quietly { stderr.close() }
    }

    private fun readLoop() {
        val reader = ProcessFrameReader(stdout)
        val reason =
            try {
                while (!ended.get()) {
                    val frame = reader.next() ?: break
                    dispatch(frame)
                }
                if (closing) ProcessChannelEndReason.CLOSED else ProcessChannelEndReason.END_OF_STREAM
            } catch (_: ProcessFrameFormatException) {
                if (closing) ProcessChannelEndReason.CLOSED else ProcessChannelEndReason.TEXT_OUTSIDE_FRAMES
            } catch (_: IOException) {
                if (closing) ProcessChannelEndReason.CLOSED else ProcessChannelEndReason.STREAM_FAILURE
            }
        end(reason)
    }

    private fun dispatch(frame: ProcessFrameReader.Frame) {
        val type = ProcessFrames.type(frame.header)
        val violations = contract.validate(currentLevel, role, ProcessDirection.UP, frame.header)
        if (ended.get()) return
        try {
            if (violations.isEmpty()) {
                listener.onMessage(ProcessMessage(checkNotNull(type), frame.header, frame.payload))
            } else {
                report(ProcessDirection.UP, type, violations)
                listener.onViolation(typeLabel(type), violations)
            }
        } catch (failure: RuntimeException) {
            // Listener failures never stop the reader; only the exception class is logged.
            warn(
                "Process channel listener failed label=$label role=${role.label} type=${typeLabel(
                    type,
                )} error=${failure.javaClass.simpleName}",
            )
        }
    }

    private fun end(reason: ProcessChannelEndReason) {
        if (!ended.compareAndSet(false, true)) return
        val line = "Process channel ended label=$label role=${role.label} reason=$reason"
        if (reason == ProcessChannelEndReason.CLOSED || reason == ProcessChannelEndReason.END_OF_STREAM) info(line) else warn(line)
        quietly { stdin.close() }
        quietly { stdout.close() }
        try {
            listener.onEnd(reason)
        } catch (failure: RuntimeException) {
            warn("Process channel listener failed label=$label role=${role.label} on end error=${failure.javaClass.simpleName}")
        }
    }

    private fun payloadViolations(
        type: String?,
        header: JsonObject,
        payload: ByteArray?,
    ): List<ProcessContractViolation> {
        val chunk = type == ProcessFrames.CHUNK
        val declared = (header["n"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        return when {
            payload == null && !chunk -> emptyList()
            payload != null && chunk && declared == payload.size.toLong() -> emptyList()
            else -> listOf(ProcessContractViolation("/n", "payload"))
        }
    }

    private fun report(
        direction: ProcessDirection,
        type: String?,
        violations: List<ProcessContractViolation>,
    ) {
        val pairs = violations.take(MAX_VIOLATIONS).joinToString(",") { "${it.pointer.ifEmpty { "/" }}:${it.keyword}" }
        violationLog.violation(
            "Runner contract violation direction=${direction.logLabel} role=${role.label} level=$currentLevel " +
                "type=${typeLabel(type)} violations=[$pairs]",
        )
    }

    private fun unavailable() = ProcessChannelException(ProcessChannelException.RUNTIME_UNAVAILABLE, retryable = true)

    private inline fun quietly(action: () -> Unit) {
        try {
            action()
        } catch (_: IOException) {
            // Already closed or broken; the generation is over either way.
        }
    }

    companion object {
        private const val MAX_VIOLATIONS = 5
        private val LABEL = Regex("[A-Za-z0-9_.-]{1,64}")
        private val TYPE = Regex("[a-z][a-z0-9-]{0,63}")
        private val logger = LoggerFactory.getLogger(ProcessChannel::class.java)

        /** Message type as it may appear in logs: the `t` when it is a plain token, never other text. */
        fun typeLabel(type: String?): String =
            when {
                type == null -> "<missing>"
                type.matches(TYPE) -> type
                else -> "<invalid>"
            }

        /** Channel over a started [process]'s stdout, stdin and stderr. Call [start] afterwards. */
        fun of(
            process: Process,
            contract: ProcessContract,
            role: ProcessRole,
            label: String,
            listener: ProcessChannelListener,
        ): ProcessChannel = ProcessChannel(contract, role, label, process.inputStream, process.outputStream, process.errorStream, listener)
    }
}
