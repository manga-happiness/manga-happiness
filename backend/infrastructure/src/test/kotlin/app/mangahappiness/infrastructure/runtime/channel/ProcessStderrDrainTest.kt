package app.mangahappiness.infrastructure.runtime.channel

import app.mangahappiness.application.models.LogFilter
import app.mangahappiness.application.models.LogLevel
import app.mangahappiness.application.models.LogOrigin
import app.mangahappiness.infrastructure.logging.LogBuffer
import app.mangahappiness.infrastructure.logging.LogBufferAppender
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.TimeUnit

class ProcessStderrDrainTest {
    private val entries = mutableListOf<ProcessLogEntry>()

    private fun drain(
        text: String,
        linesPerWindow: Int = 100,
    ): List<ProcessLogEntry> {
        ProcessStderrDrain(ByteArrayInputStream(text.encodeToByteArray()), entries::add, linesPerWindow = linesPerWindow).run()
        return entries
    }

    private fun line(
        message: String = "page without image",
        extra: String = "",
        level: String = "warn",
    ) = """{"v":1,"t":"2026-12-03T10:15:30.123Z","l":"$level","m":"$message"$extra}""" + "\n"

    @Test
    fun `a valid line keeps its level, context and tags`() {
        val entry =
            drain(line(extra = ""","ctx":{"source":"pt.mangaflix","op":"op-1"},"tags":{"cdn":"b"}""")).single()
        assertEquals(
            ProcessLogEntry(
                LogLevel.WARN,
                "page without image",
                mapOf("source" to "pt.mangaflix", "op" to "op-1"),
                mapOf("cdn" to "b"),
            ),
            entry,
        )
    }

    @Test
    fun `tags out of format or beyond eight and unknown context keys are dropped`() {
        val tags = (1..12).joinToString(",") { "\"k$it\":\"v\"" }
        val entry =
            drain(line(extra = ""","ctx":{"source":"a","origin":"solver"},"tags":{"Bad Key":"x",$tags}""")).single()
        assertEquals(mapOf("source" to "a"), entry.context)
        assertEquals((1..8).associate { "k$it" to "v" }, entry.tags)
        assertEquals("page without image", entry.message)
    }

    @Test
    fun `invalid JSON, unknown fields and free text become INFO text and are counted`() {
        val result =
            drain(
                "{not json\n" +
                    line(extra = ""","origin":"solver"""") +
                    """{"v":1,"t":"x","l":"fatal","m":"m"}""" + "\n" +
                    "Error: Cannot find module\n",
            )
        assertEquals(listOf(LogLevel.INFO, LogLevel.INFO, LogLevel.INFO, LogLevel.INFO, LogLevel.WARN), result.map { it.level })
        assertEquals("{not json", result[0].message)
        assertEquals("Error: Cannot find module", result[3].message)
        assertTrue(result.last().message.startsWith("invalid=3 "))
    }

    @Test
    fun `a line over 16 KiB is cut and its JSON is kept as text`() {
        val result = drain(line(message = "x".repeat(20 * 1024)) + "after\n")
        assertEquals(LogLevel.INFO, result[0].level)
        assertTrue(result[0].truncated)
        assertTrue(result[0].message.length <= 16 * 1024)
        assertEquals("after", result[1].message)
        assertFalse(result.any { it.message.startsWith("invalid=") })
    }

    @Test
    fun `control characters and ANSI sequences are removed from every value`() {
        val result =
            drain(
                "a\u001b[31mred\u001b[0m\u0007\u202Ebidi\n" +
                    line(message = "m\u001b[1mbold\u0000", extra = ""","tags":{"cdn":"b\u0007"}"""),
            )
        assertEquals("aredbidi", result[0].message)
        assertEquals("mbold", result[1].message)
        assertEquals(mapOf("cdn" to "b"), result[1].tags)
    }

    @Test
    fun `high volume is rate-limited without blocking the writer`() {
        val input = PipedInputStream(64 * 1024)
        val output = PipedOutputStream(input)
        val thread = Thread.ofPlatform().start(ProcessStderrDrain(input as InputStream, entries::add)::run)
        output.use { stream -> repeat(50_000) { stream.write(line(message = "line $it").encodeToByteArray()) } }
        thread.join(TimeUnit.SECONDS.toMillis(30))
        assertFalse(thread.isAlive)
        assertEquals(101, entries.size)
        assertEquals("suppressed=49900 stderr line(s) over the rate limit", entries.last().message)
    }

    @Test
    fun `trace traffic cannot exhaust the budget for warnings and errors`() {
        val records = drain(line(level = "trace").repeat(5) + line() + line(level = "error"), linesPerWindow = 2)
        assertEquals(listOf(LogLevel.TRACE, LogLevel.TRACE, LogLevel.WARN, LogLevel.ERROR, LogLevel.WARN), records.map { it.level })
        assertEquals("suppressed=3 stderr line(s) over the rate limit", records.last().message)
    }

    @Test
    fun `a solver line reaches the buffer with the solver origin and channel label whatever it claims`() {
        val buffer = LogBuffer(1024L * 1024)
        LogBufferAppender.attach(buffer).use {
            ProcessStderrDrain(
                ByteArrayInputStream(
                    line(extra = ""","ctx":{"source":"pt.a"},"tags":{"process":"runner-g9","origin":"runner"}""").encodeToByteArray(),
                ),
                ProcessLogWriter.of(ProcessRole.SOLVER, "solver-3"),
            ).run()
        }
        val record = buffer.page(LogFilter(origins = setOf(LogOrigin.SOLVER)), null, null, 10).records.single()
        assertEquals("solver-3", record.label)
        assertEquals(LogLevel.WARN, record.level)
        assertEquals(mapOf("source" to "pt.a"), record.context)
        assertEquals(mapOf("process" to "runner-g9", "origin" to "runner"), record.tags)
    }
}
