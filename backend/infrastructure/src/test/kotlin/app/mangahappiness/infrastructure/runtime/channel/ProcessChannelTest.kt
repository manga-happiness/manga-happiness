package app.mangahappiness.infrastructure.runtime.channel

import app.mangahappiness.application.models.LogLevel
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class ProcessChannelTest {
    private val contract = ProcessContract.bundled
    private val warnings = CopyOnWriteArrayList<String>()
    private val infos = CopyOnWriteArrayList<String>()
    private val stderrLines = CopyOnWriteArrayList<ProcessLogEntry>()
    private val listener = RecordingListener()
    private val written = ByteArrayOutputStream()

    private fun channel(
        stdout: InputStream,
        stderr: InputStream = ByteArrayInputStream(ByteArray(0)),
    ) = ProcessChannel(
        contract,
        ProcessRole.RUNNER,
        "runner-g1",
        stdout,
        written,
        stderr,
        listener,
        warn = warnings::add,
        info = infos::add,
        stderrSink = stderrLines::add,
    )

    private fun frames(vararg frames: ByteArray) = ByteArrayInputStream(frames.reduce(ByteArray::plus))

    private fun frame(
        header: String,
        payload: ByteArray = ByteArray(0),
    ): ByteArray {
        val body = header.encodeToByteArray() + '\n'.code.toByte() + payload
        return length(body.size) + body
    }

    private fun length(size: Int) = byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte())

    private fun logs() = warnings + infos

    private val hello = """{"t":"hello","role":"runner","version":"1.2.3","contract":["1.0"],"manifestVersions":[1]}"""

    @Test
    fun `a valid message is delivered with its fields`() {
        channel(frames(frame(hello), frame("""{"t":"heartbeat","at":42,"rss":1000}"""))).start()

        assertEquals(ProcessChannelEndReason.END_OF_STREAM, listener.awaitEnd())
        assertEquals(listOf("hello", "heartbeat"), listener.messages.map { it.type })
        val heartbeat = listener.messages[1].header
        assertEquals(42L, heartbeat["at"]!!.jsonPrimitive.long)
        assertEquals(1000L, heartbeat["rss"]!!.jsonPrimitive.long)
        assertEquals(
            "1.2.3",
            listener.messages[0]
                .header["version"]!!
                .jsonPrimitive.content,
        )
        assertTrue(listener.violations.isEmpty())
    }

    @Test
    fun `a schema violation is logged without values and the message is not delivered`() {
        channel(frames(frame("""{"t":"heartbeat","at":"secret-value-123"}"""), frame("""{"t":"ready"}"""))).start()

        listener.awaitEnd()
        assertEquals(listOf("ready"), listener.messages.map { it.type })
        assertEquals("heartbeat", listener.violations.single().first)
        assertTrue(ProcessContractViolation("/at", "type") in listener.violations.single().second)
        val line = warnings.single { "contract violation" in it }
        assertTrue("direction=incoming" in line && "type=heartbeat" in line && "/at:type" in line, line)
        assertFalse(logs().any { "secret-value-123" in it })
    }

    @Test
    fun `loose text on stdout ends the generation once without logging the text`() {
        channel(frames(frame(hello), "hello world, a source printed this\n".encodeToByteArray(), frame("""{"t":"ready"}"""))).start()

        assertEquals(ProcessChannelEndReason.TEXT_OUTSIDE_FRAMES, listener.awaitEnd())
        Thread.sleep(200)
        assertEquals(listOf(ProcessChannelEndReason.TEXT_OUTSIDE_FRAMES), listener.ends.toList())
        assertEquals(listOf("hello"), listener.messages.map { it.type })
        assertTrue(logs().any { "reason=TEXT_OUTSIDE_FRAMES" in it })
        assertFalse(logs().any { "world" in it || "source printed" in it })
    }

    @Test
    fun `malformed frames are text outside the frame format`() {
        val cases =
            listOf(
                length(0),
                length(ProcessFrames.FRAME_MAX_BYTES + 1),
                length(5) + "{}{}x".encodeToByteArray(),
                frame("[1,2]"),
                frame("""{"t":"ready"}""", byteArrayOf(1)),
                frame("""{"t":"ready"}""").copyOf(8),
                frame("""{"t":"chunk","op":"a","n":4}""", byteArrayOf(1, 2, 3)),
            )
        for (bytes in cases) {
            val recording = RecordingListener()
            ProcessChannel(
                contract,
                ProcessRole.RUNNER,
                "runner-g1",
                ByteArrayInputStream(bytes),
                written,
                ByteArrayInputStream(ByteArray(0)),
                recording,
                warnings::add,
                infos::add,
                stderrLines::add,
            ).start()
            assertEquals(ProcessChannelEndReason.TEXT_OUTSIDE_FRAMES, recording.awaitEnd())
            assertTrue(recording.messages.isEmpty())
        }
    }

    @Test
    fun `chunk frames deliver the exact payload bytes`() {
        val payload = Random(7).nextBytes(ProcessFrames.CHUNK_MAX_BYTES)
        val small = byteArrayOf(0, '\n'.code.toByte(), -1, 13)
        channel(
            frames(
                frame("""{"t":"chunk","op":"op-1","n":${payload.size}}""", payload),
                frame("""{"t":"chunk","op":"op-1","n":4}""", small),
                frame("""{"t":"stream-end","op":"op-1","bytes":${payload.size + 4}}"""),
            ),
        ).start()

        assertEquals(ProcessChannelEndReason.END_OF_STREAM, listener.awaitEnd())
        assertEquals(listOf("chunk", "chunk", "stream-end"), listener.messages.map { it.type })
        assertArrayEquals(payload, listener.messages[0].payload)
        assertArrayEquals(small, listener.messages[1].payload)
        assertEquals(null, listener.messages[2].payload)
    }

    @Test
    fun `an oversize chunk is fatal`() {
        val payload = ByteArray(ProcessFrames.CHUNK_MAX_BYTES + 1)
        channel(frames(frame("""{"t":"chunk","op":"op-1","n":${payload.size}}""", payload), frame("""{"t":"ready"}"""))).start()

        assertEquals(ProcessChannelEndReason.TEXT_OUTSIDE_FRAMES, listener.awaitEnd())
        assertTrue(listener.messages.isEmpty())
    }

    @Test
    fun `an outgoing invalid message is refused before writing`() {
        val channel = channel(ByteArrayInputStream(ByteArray(0)))
        val failure =
            assertThrows<ProcessChannelException> {
                channel.send(
                    buildJsonObject {
                        put("t", "cancel")
                        put("op", "secret value!")
                    },
                )
            }

        assertEquals("RUNNER_CONTRACT_VIOLATION", failure.code)
        assertFalse(failure.retryable)
        assertEquals(0, written.size())
        val line = warnings.single()
        assertTrue("direction=outgoing" in line && "type=cancel" in line && "/op:pattern" in line, line)
        assertFalse("secret value" in line)
        assertFalse("secret value" in failure.message.orEmpty())
    }

    @Test
    fun `an outgoing valid message is written as one frame`() {
        val channel = channel(ByteArrayInputStream(ByteArray(0)))
        val header =
            buildJsonObject {
                put("t", "cancel")
                put("op", "op-1")
            }
        channel.send(header)

        val reader = ProcessFrameReader(ByteArrayInputStream(written.toByteArray()))
        assertEquals(header, reader.next()!!.header)
        assertEquals(null, reader.next())
    }

    @Test
    fun `sending on an ended channel is unavailable and retryable`() {
        val channel = channel(ByteArrayInputStream(ByteArray(0)))
        channel.close()
        val failure =
            assertThrows<ProcessChannelException> {
                channel.send(
                    buildJsonObject {
                        put("t", "cancel")
                        put("op", "op-1")
                    },
                )
            }

        assertEquals("RUNTIME_UNAVAILABLE", failure.code)
        assertTrue(failure.retryable)
        assertEquals(listOf(ProcessChannelEndReason.CLOSED), listener.ends.toList())
    }

    @Test
    fun `an undeclared outgoing type fails naming the type`() {
        val channel = channel(ByteArrayInputStream(ByteArray(0)))
        val failure = assertThrows<ProcessChannelException> { channel.send(buildJsonObject { put("t", "snapshot") }) }

        assertEquals("RUNNER_CONTRACT_VIOLATION", failure.code)
        assertEquals(0, written.size())
        val line = warnings.single()
        assertTrue("type=snapshot" in line && "/t:unknown-message" in line, line)
    }

    @Test
    fun `an undeclared incoming type is a violation naming the type`() {
        channel(frames(frame("""{"t":"snapshot","cursor":"private-cursor"}"""), frame("""{"t":"welcome"}"""))).start()

        listener.awaitEnd()
        assertTrue(listener.messages.isEmpty())
        assertEquals(listOf("snapshot", "welcome"), listener.violations.map { it.first })
        assertTrue(listener.violations.all { ProcessContractViolation("/t", "unknown-message") in it.second })
        assertTrue(warnings.any { "type=snapshot" in it && "/t:unknown-message" in it })
        assertFalse(logs().any { "private-cursor" in it })
    }

    @Test
    fun `the level is agreed once and only with a declared level`() {
        val channel = channel(ByteArrayInputStream(ByteArray(0)))
        assertEquals(ProcessContract.HANDSHAKE_LEVEL, channel.level)
        assertThrows<IllegalArgumentException> { channel.agree("9.9") }
        channel.agree("1.0")
        assertThrows<IllegalStateException> { channel.agree("1.0") }
        assertEquals("1.0", channel.level)
    }

    @Test
    fun `stderr lines are sanitized, capped and rate-limited`() {
        val stderr = ("a\u001b[31mred\u0007‮bidi\n" + "y".repeat(5000) + "\n" + "z\n".repeat(500)).encodeToByteArray()
        channel(ByteArrayInputStream(ByteArray(0)), ByteArrayInputStream(stderr)).start()

        listener.awaitEnd()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (stderrLines.none { "suppressed=" in it.message } && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals("aredbidi", stderrLines[0].message)
        assertEquals(LogLevel.INFO, stderrLines[0].level)
        assertFalse(stderrLines[1].truncated)
        assertEquals(5000, stderrLines[1].message.length)
        assertEquals(101, stderrLines.size)
        assertTrue("suppressed=402" in stderrLines.last().message, stderrLines.last().message)
    }

    @Test
    fun `voluminous stderr does not stall frames from a real child process`() {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val builder = ProcessBuilder(java, FakeRunnerChild::class.java.name, "200", (40 * 1024).toString())
        // The classpath goes through the environment to stay clear of command-line length limits.
        builder.environment()["CLASSPATH"] = System.getProperty("java.class.path")
        val process = builder.start()
        try {
            ProcessChannel(
                contract,
                ProcessRole.RUNNER,
                "runner-g2",
                process.inputStream,
                process.outputStream,
                process.errorStream,
                listener,
                warnings::add,
                infos::add,
                stderrLines::add,
            ).start()

            assertEquals(ProcessChannelEndReason.END_OF_STREAM, listener.awaitEnd(60))
            assertTrue(process.waitFor(60, TimeUnit.SECONDS))
            assertEquals(200, listener.messages.size)
            assertEquals((0L until 200L).toList(), listener.messages.map { it.header["at"]!!.jsonPrimitive.long })
            assertTrue(listener.violations.isEmpty())
        } finally {
            process.destroyForcibly()
        }
    }
}
