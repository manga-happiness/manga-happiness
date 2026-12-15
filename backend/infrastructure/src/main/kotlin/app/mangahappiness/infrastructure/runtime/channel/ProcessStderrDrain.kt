package app.mangahappiness.infrastructure.runtime.channel

import app.mangahappiness.application.models.LogFields
import app.mangahappiness.application.models.LogLevel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.time.Duration

/**
 * Drains a child's stderr continuously so a full pipe never blocks the child, and forwards its
 * records to [sink]. Each line is capped at [maxLineBytes]; a line starting with `{` that is a
 * `ProcessLogLine` of the [contract] (after dropping tags out of format beyond the limit and
 * unknown context keys, and removing control characters) becomes a structured record at its level.
 * Any other line, cut or invalid JSON included, becomes sanitized [LogLevel.INFO] text: it never
 * ends the generation nor counts as a contract violation. Records go out under a per-window rate
 * limit with a separate budget for trace records; suppressed and invalid lines are reported as
 * counts only. Memory stays bounded however long a line is.
 */
internal class ProcessStderrDrain(
    private val input: InputStream,
    private val sink: (ProcessLogEntry) -> Unit,
    private val contract: ProcessContract = ProcessContract.bundled,
    private val maxLineBytes: Int = 16 * 1024,
    private val linesPerWindow: Int = 100,
    private val window: Duration = Duration.ofSeconds(10),
    private val now: () -> Long = System::nanoTime,
) {
    private val line = ByteArrayOutputStream()
    private var truncated = false
    private var windowStart = now()
    private var written = 0
    private var traceWritten = 0
    private var suppressed = 0L
    private var invalid = 0L

    /** Reads until end of stream or a read failure; never throws. */
    fun run() {
        val buffer = ByteArray(BUFFER_BYTES)
        try {
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                for (index in 0 until read) {
                    val byte = buffer[index]
                    when {
                        byte == NEWLINE -> emit()
                        line.size() < maxLineBytes -> line.write(byte.toInt())
                        else -> truncated = true
                    }
                }
            }
        } catch (_: IOException) {
            // The stream closed with the generation; nothing else to drain.
        }
        if (line.size() > 0) emit()
        report()
    }

    private fun emit() {
        val raw = line.toByteArray().decodeToString()
        val cut = truncated
        line.reset()
        truncated = false
        val entry = (if (!cut) structured(raw) else null) ?: text(raw, cut) ?: return
        val time = now()
        if (time - windowStart >= window.toNanos()) {
            report()
            windowStart = time
            written = 0
            traceWritten = 0
        }
        val trace = entry.level == LogLevel.TRACE
        if ((if (trace) traceWritten else written) >= linesPerWindow) {
            suppressed++
            return
        }
        if (trace) traceWritten++ else written++
        deliver(entry)
    }

    private fun text(
        raw: String,
        cut: Boolean,
    ): ProcessLogEntry? {
        val text = sanitize(raw).trimEnd()
        if (text.isBlank()) return null
        return ProcessLogEntry(LogLevel.INFO, text, truncated = cut)
    }

    private fun structured(raw: String): ProcessLogEntry? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith('{')) return null
        val parsed = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull() as? JsonObject
        val line = parsed?.let(::normalize)
        if (line == null || !contract.validLogLine(line)) {
            invalid++
            return null
        }
        val level = LogLevel.of(line.string("l").orEmpty()) ?: return null
        return ProcessLogEntry(
            level = level,
            message = line.string("m").orEmpty(),
            context = line.strings("ctx"),
            tags = line.strings("tags"),
        )
    }

    /**
     * [line] with control characters removed from its values, only known context keys and at most
     * [LogFields.TAGS_MAX] tags in format; the rest is left for the contract to judge.
     */
    private fun normalize(line: JsonObject): JsonObject {
        val fields = line.toMutableMap()
        (fields["m"] as? JsonPrimitive)?.takeIf { it.isString }?.let { fields["m"] = JsonPrimitive(sanitize(it.content)) }
        (fields["ctx"] as? JsonObject)?.let { context ->
            fields["ctx"] =
                JsonObject(
                    context
                        .mapNotNull { (key, value) ->
                            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::sanitize)
                            if (key in LogFields.CONTEXT_KEYS && text != null &&
                                LogFields.isContextValue(text)
                            ) {
                                key to JsonPrimitive(text)
                            } else {
                                null
                            }
                        }.toMap(),
                )
        }
        (fields["tags"] as? JsonObject)?.let { tags ->
            fields["tags"] =
                JsonObject(
                    tags
                        .mapNotNull { (key, value) ->
                            val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content?.let(::sanitize)
                            if (LogFields.isTagKey(key) && text != null && LogFields.isTagValue(text)) key to JsonPrimitive(text) else null
                        }.take(LogFields.TAGS_MAX)
                        .toMap(),
                )
        }
        return JsonObject(fields)
    }

    private fun report() {
        if (suppressed > 0) {
            deliver(ProcessLogEntry(LogLevel.WARN, "suppressed=$suppressed stderr line(s) over the rate limit"))
            suppressed = 0
        }
        if (invalid > 0) {
            deliver(ProcessLogEntry(LogLevel.WARN, "invalid=$invalid structured stderr line(s) kept as text"))
            invalid = 0
        }
    }

    private fun deliver(entry: ProcessLogEntry) {
        try {
            sink(entry)
        } catch (_: RuntimeException) {
            // Logging must never stop the drain; the pipe has to keep flowing.
        }
    }

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun JsonObject.strings(key: String): Map<String, String> =
        (this[key] as? JsonObject)
            ?.mapNotNull { (name, value: JsonElement) -> (value as? JsonPrimitive)?.content?.let { name to it } }
            ?.toMap()
            .orEmpty()

    companion object {
        private const val BUFFER_BYTES = 8192
        private const val NEWLINE = '\n'.code.toByte()
        private val ANSI = Regex("\u001B(?:\\[[0-?]*[ -/]*[@-~]|][^\u0007\u001B]*(?:\u0007|\u001B\\\\)|[@-Z\\\\-_])")

        /** [text] without ANSI escape sequences, control and format characters; tabs become spaces. */
        fun sanitize(text: String): String =
            buildString(text.length) {
                for (char in ANSI.replace(text, "")) {
                    when {
                        char == '\t' -> append(' ')
                        Character.isISOControl(char) -> Unit
                        Character.getType(char) == Character.FORMAT.toInt() -> Unit
                        else -> append(char)
                    }
                }
            }
    }
}
