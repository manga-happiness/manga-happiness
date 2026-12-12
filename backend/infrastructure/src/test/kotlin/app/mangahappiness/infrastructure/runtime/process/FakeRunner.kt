package app.mangahappiness.infrastructure.runtime.process

import app.mangahappiness.infrastructure.runtime.channel.ProcessFrameReader
import app.mangahappiness.infrastructure.runtime.channel.ProcessFrames
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.Channels
import java.nio.channels.Pipe
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * An in-memory runner process speaking the v4 frames, scripted by the test: it says `hello`,
 * answers `welcome` with `ready`, records every frame the backend writes and answers requests
 * with valid replies. [onSubmit] decides what an operation does; [exit] simulates a crash.
 */
internal class FakeRunner(
    private val hello: JsonObject = HELLO,
    val onSubmit: (FakeRunner, JsonObject) -> Unit = { runner, command -> runner.operation(command, "RUNNING") },
    /** Exits with this status at once, before any frame (the launcher refusing to start). */
    private val exitOnStart: Int? = null,
) : RunnerProcess {
    private val up = Pipe.open()
    private val down = Pipe.open()
    private val errors = Pipe.open()
    private val exited = CountDownLatch(1)
    private val output: OutputStream = Channels.newOutputStream(up.sink())
    private val writeLock = Any()

    /** Every frame header the backend wrote, in order. */
    val received = CopyOnWriteArrayList<JsonObject>()

    /** The environment and command it was started with. */
    var environment: Map<String, String> = emptyMap()
    var command: List<String> = emptyList()

    @Volatile var rss: Long? = null

    @Volatile private var status: Int? = null

    override val stdout: InputStream = Channels.newInputStream(up.source())
    override val stdin: OutputStream = Channels.newOutputStream(down.sink())
    override val stderr: InputStream = Channels.newInputStream(errors.source())

    override val isAlive: Boolean get() = exited.count > 0

    fun start() {
        if (exitOnStart != null) {
            exit(exitOnStart)
            return
        }
        Thread
            .ofPlatform()
            .daemon(true)
            .name("fake-runner")
            .start(::loop)
        send(hello)
    }

    fun types(): List<String> = received.map { (it["t"] as JsonPrimitive).content }

    fun submitted(): List<JsonObject> = received.filter { it["t"] == JsonPrimitive("submit") }

    /** Sends a heartbeat with [operations] active operations. */
    fun heartbeat(operations: Int = 0) =
        send(
            buildJsonObject {
                put("t", "heartbeat")
                put("at", System.currentTimeMillis())
                rss?.let { put("rss", it) }
                put("operations", operations)
            },
        )

    /** Publishes the snapshot of [command]'s operation in [state], with [extra] fields. */
    fun operation(
        command: JsonObject,
        state: String,
        extra: Map<String, JsonElement> = emptyMap(),
    ) = send(
        buildJsonObject {
            put("t", "operation")
            put(
                "operation",
                JsonObject(
                    buildJsonObject {
                        put("operationId", command["operationId"]!!)
                        put("sourceId", command["sourceId"]!!)
                        put("sourceRevision", command["sourceRevision"]!!)
                        put("method", command["method"]!!)
                        put("sessionId", "session-1")
                        put("generation", 1)
                        put("revision", 1)
                        put("state", state)
                        put("startedAt", 1)
                        put("updatedAt", 1)
                        put("expiresAt", 1)
                    } + extra,
                ),
            )
        },
    )

    /** Streams [bytes] for [command] in one chunk, then ends the stream when [end] is true. */
    fun stream(
        command: JsonObject,
        bytes: ByteArray,
        end: Boolean = true,
    ) {
        operation(
            command,
            "STREAMING",
            mapOf(
                "stream" to
                    buildJsonObject {
                        put("contentType", "image/png")
                        put("contentLength", bytes.size)
                    },
            ),
        )
        val op = (command["operationId"] as JsonPrimitive).content
        send(
            buildJsonObject {
                put("t", "chunk")
                put("op", op)
                put("n", bytes.size)
            },
            bytes,
        )
        if (end) {
            send(
                buildJsonObject {
                    put("t", "stream-end")
                    put("op", op)
                    put("bytes", bytes.size)
                },
            )
            operation(command, "STREAMED")
        }
    }

    fun send(
        header: JsonObject,
        payload: ByteArray? = null,
    ) {
        synchronized(writeLock) {
            try {
                output.write(ProcessFrames.encode(header, payload))
                output.flush()
            } catch (_: IOException) {
                // The backend closed the channel.
            }
        }
    }

    /** Simulates the process ending on its own (a crash): stdout and stderr end. */
    fun exit(code: Int = 0) {
        if (exited.count == 0L) return
        status = code
        exited.countDown()
        runCatching { up.sink().close() }
        runCatching { errors.sink().close() }
        runCatching { down.source().close() }
    }

    override fun waitFor(timeout: Duration): Boolean = exited.await(timeout.toMillis(), TimeUnit.MILLISECONDS)

    override fun destroy() = exit()

    override fun destroyForcibly() = exit()

    override fun residentBytes(): Long? = null

    override fun exitCode(): Int? = status

    private fun loop() {
        val reader = ProcessFrameReader(Channels.newInputStream(down.source()))
        try {
            while (true) {
                val frame = reader.next() ?: break
                val header = frame.header
                received += header
                when ((header["t"] as JsonPrimitive).content) {
                    "welcome" -> {
                        send(buildJsonObject { put("t", "ready") })
                        heartbeat()
                    }

                    "submit" -> {
                        onSubmit(this, header)
                    }

                    "request" -> {
                        reply(header)
                    }
                }
            }
        } catch (_: Exception) {
            // The pipe closed.
        }
        // End of stdin ends the generation, as the real runner does.
        exit()
    }

    private fun reply(request: JsonObject) {
        val rid = (request["rid"] as JsonPrimitive).longOrNull!!
        val of = (request["of"] as JsonPrimitive).content
        val data: JsonElement =
            when (of) {
                "load-revision" -> {
                    buildJsonObject {
                        put("sourceId", request["sourceId"]!!)
                        put("revision", request["revision"]!!)
                        putJsonObject("source") {
                            put("id", request["sourceId"]!!)
                            put("name", "Fake")
                            put("language", "en")
                            put("version", "1.0.0")
                            put("capabilities", CAPABILITIES)
                            put("sourceRevision", request["revision"]!!)
                        }
                    }
                }

                "revoke-revision" -> {
                    buildJsonObject {
                        put("sourceId", request["sourceId"]!!)
                        put("revision", request["revision"]!!)
                    }
                }

                "usage" -> {
                    buildJsonObject { put("revisions", buildJsonArray {}) }
                }

                "configure" -> {
                    request["settings"]!!
                }

                "configure-network" -> {
                    buildJsonObject {}
                }

                else -> {
                    send(
                        buildJsonObject {
                            put("t", "error")
                            put("rid", rid)
                            putJsonObject("error") {
                                put("code", "UNSUPPORTED")
                                put("message", "Not in the fake")
                                put("retryable", false)
                            }
                        },
                    )
                    return
                }
            }
        send(
            buildJsonObject {
                put("t", "reply")
                put("rid", rid)
                put("of", of)
                put("data", data)
            },
        )
    }

    companion object {
        val CAPABILITIES =
            buildJsonObject {
                listOf("popular", "latestUpdates", "filters", "dynamicFilters", "preferences", "browserVerification", "imageUrlResolution")
                    .forEach { put(it, false) }
            }

        val HELLO =
            buildJsonObject {
                put("t", "hello")
                put("role", "runner")
                put("version", "1.0.0")
                put("contract", buildJsonArray { add(JsonPrimitive("1.0")) })
                put("manifestVersions", buildJsonArray { add(JsonPrimitive(1)) })
            }
    }
}

/** Launches [FakeRunner]s made by [factory] and remembers them. */
internal class FakeLauncher(
    private val factory: () -> FakeRunner = { FakeRunner() },
) : RunnerProcessLauncher {
    val started = CopyOnWriteArrayList<FakeRunner>()

    @Volatile var failing = false

    override fun start(
        command: List<String>,
        environment: Map<String, String>,
        directory: Path,
    ): RunnerProcess {
        if (failing) throw IOException("cannot start")
        return factory().also {
            it.command = command
            it.environment = environment
            started += it
            it.start()
        }
    }

    val last: FakeRunner get() = started.last()
}
