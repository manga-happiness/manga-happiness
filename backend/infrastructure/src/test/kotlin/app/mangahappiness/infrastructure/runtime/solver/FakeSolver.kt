package app.mangahappiness.infrastructure.runtime.solver

import app.mangahappiness.infrastructure.runtime.channel.ProcessContract
import app.mangahappiness.infrastructure.runtime.channel.ProcessDirection
import app.mangahappiness.infrastructure.runtime.channel.ProcessFrameReader
import app.mangahappiness.infrastructure.runtime.channel.ProcessFrames
import app.mangahappiness.infrastructure.runtime.channel.ProcessRole
import app.mangahappiness.infrastructure.runtime.process.RunnerProcess
import app.mangahappiness.infrastructure.runtime.process.RunnerProcessLauncher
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
 * An in-memory solver process speaking the v4 frames with role `solver`. Browser requests are
 * answered at once (`open-browser` with [vnc]); `solve` requests wait for the test ([grant] or
 * [refuse]). Every frame the backend writes is validated against the contract and recorded.
 */
class FakeSolver(
    private val vnc: Boolean = false,
    private val exitCode: Int? = null,
    /** The contract level this solver offers and validates by. */
    private val level: String = "1.0",
    /** Whether every browser fails to open. */
    private val refusesBrowsers: Boolean = false,
) : RunnerProcess {
    private val up = Pipe.open()
    private val down = Pipe.open()
    private val errors = Pipe.open()
    private val exited = CountDownLatch(1)
    private val output: OutputStream = Channels.newOutputStream(up.sink())
    private val writeLock = Any()

    @Volatile private var code: Int? = null

    val received = CopyOnWriteArrayList<JsonObject>()
    var environment: Map<String, String> = emptyMap()
    var command: List<String> = emptyList()

    override val stdout: InputStream = Channels.newInputStream(up.source())
    override val stdin: OutputStream = Channels.newOutputStream(down.sink())
    override val stderr: InputStream = Channels.newInputStream(errors.source())
    override val isAlive: Boolean get() = exited.count > 0

    fun start() {
        if (exitCode != null) {
            exit(exitCode)
            return
        }
        Thread
            .ofPlatform()
            .daemon(true)
            .name("fake-solver")
            .start(::loop)
        send(
            buildJsonObject {
                put("t", "hello")
                put("role", "solver")
                put("version", "1.0.0")
                put("contract", buildJsonArray { add(JsonPrimitive(level)) })
            },
        )
    }

    fun requests(of: String): List<JsonObject> = received.filter { it["t"] == JsonPrimitive("request") && it["of"] == JsonPrimitive(of) }

    /** Answers the solve request [rid] with a delivery name. */
    fun grant(rid: Long) =
        reply(
            rid,
            "solve",
            buildJsonObject {
                put("userAgent", "Solved/1")
                put("delivery", "a".repeat(32))
                put("challenge", false)
            },
        )

    /** Answers the `deliver-page` request [rid] with the names of its files. */
    fun deliver(rid: Long) =
        reply(
            rid,
            "deliver-page",
            buildJsonObject {
                put("page", "c".repeat(32))
                put("delivery", "d".repeat(32))
            },
        )

    fun refuse(
        rid: Long,
        code: String = "CHALLENGE_SOLVER_FAILED",
    ) = send(
        buildJsonObject {
            put("t", "error")
            put("rid", rid)
            putJsonObject("error") {
                put("code", code)
                put("message", "Fake failure")
                put("retryable", true)
            }
        },
    )

    fun reply(
        rid: Long,
        of: String,
        data: JsonElement,
    ) = send(
        buildJsonObject {
            put("t", "reply")
            put("rid", rid)
            put("of", of)
            put("data", data)
        },
    )

    fun send(header: JsonObject) {
        synchronized(writeLock) {
            try {
                output.write(ProcessFrames.encode(header))
                output.flush()
            } catch (_: IOException) {
                // The backend closed the channel.
            }
        }
    }

    fun exit(status: Int = 0) {
        if (exited.count == 0L) return
        code = status
        exited.countDown()
        runCatching { up.sink().close() }
        runCatching { errors.sink().close() }
        runCatching { down.source().close() }
    }

    override fun waitFor(timeout: Duration): Boolean = exited.await(timeout.toMillis(), TimeUnit.MILLISECONDS)

    override fun destroy() = exit(143)

    override fun destroyForcibly() = exit(137)

    override fun exitCode(): Int? = code

    private fun loop() {
        val reader = ProcessFrameReader(Channels.newInputStream(down.source()))
        try {
            while (true) {
                val frame = reader.next() ?: break
                val header = frame.header
                val violations = ProcessContract.bundled.validate(level, ProcessRole.SOLVER, ProcessDirection.DOWN, header)
                check(violations.isEmpty()) { "Backend wrote an invalid solver frame: $violations" }
                received += header
                when ((header["t"] as JsonPrimitive).content) {
                    "welcome" -> send(buildJsonObject { put("t", "ready") })
                    "request" -> answer(header)
                }
            }
        } catch (_: Exception) {
            // The pipe closed.
        }
        exit(0)
    }

    private fun answer(request: JsonObject) {
        val rid = (request["rid"] as JsonPrimitive).longOrNull!!
        val of = (request["of"] as JsonPrimitive).content
        when (of) {
            "open-browser" -> {
                if (refusesBrowsers) return refuse(rid)
                reply(
                    rid,
                    of,
                    buildJsonObject {
                        put("browser", request["browser"]!!)
                        put("vnc", vnc)
                        if ("service" in request) put("userAgent", "Solver browser/1")
                    },
                )
            }

            "close-browser" -> {
                reply(
                    rid,
                    of,
                    buildJsonObject {
                        put("browser", request["browser"]!!)
                        put("delivery", kotlinx.serialization.json.JsonNull)
                    },
                )
            }

            "browser" -> {
                reply(rid, of, buildJsonObject { put("urls", buildJsonArray { add(JsonPrimitive("https://fixture.invalid/1.png")) }) })
            }

            // `solve` and `deliver-page` wait for the test.
            else -> {}
        }
    }
}

/** Launches [FakeSolver]s made by [factory] and remembers them. */
class FakeSolverLauncher(
    private val factory: () -> FakeSolver = { FakeSolver() },
) : RunnerProcessLauncher {
    val started = CopyOnWriteArrayList<FakeSolver>()

    override fun start(
        command: List<String>,
        environment: Map<String, String>,
        directory: Path,
    ): RunnerProcess =
        factory().also {
            it.command = command
            it.environment = environment
            started += it
            it.start()
        }
}
