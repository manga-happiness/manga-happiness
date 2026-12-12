package app.mangahappiness.infrastructure.logging

import app.mangahappiness.application.models.LogCursor
import app.mangahappiness.application.models.LogFilter
import app.mangahappiness.application.models.LogGap
import app.mangahappiness.application.models.LogLevel
import app.mangahappiness.application.models.LogOrigin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LogBufferTest {
    private var now = 1_000L
    private val runId = "0a1b-2c"

    private fun buffer(limit: Long = 1024L * 1024) = LogBuffer(limit, { now++ }, runId)

    private fun LogBuffer.add(
        message: String,
        level: LogLevel = LogLevel.INFO,
        origin: LogOrigin = LogOrigin.BACKEND,
        context: Map<String, String> = emptyMap(),
        tags: Map<String, String> = emptyMap(),
        stack: String? = null,
    ) = append(level, origin, null, "test", message, stack, context, tags, truncated = false)

    @Test
    fun `the oldest records leave when the limit is reached`() {
        val logs = buffer(limit = 4096)
        repeat(100) { logs.add("message $it ${"x".repeat(100)}") }
        val page = logs.page(LogFilter(), null, null, 1000)
        assertTrue(logs.size() <= 4096)
        assertEquals(100L, page.records.last().sequence)
        assertTrue(page.records.first().sequence > 1)
        assertEquals((page.records.first().sequence..100L).toList(), page.records.map { it.sequence })
        assertEquals(LogGap.RETENTION, logs.page(LogFilter(), LogCursor(runId, 0), null, 10).gap)
    }

    @Test
    fun `a smaller limit evicts at once`() {
        val logs = buffer()
        repeat(200) { logs.add("x".repeat(1000)) }
        val before = logs.size()
        logs.resize(8 * 1024)
        assertTrue(logs.size() <= 8 * 1024 && logs.size() < before)
        assertTrue(logs.page(LogFilter(), null, null, 1000).records.size < 10)
    }

    @Test
    fun `an oversized record keeps its first 64 KiB and is marked truncated`() {
        val logs = buffer(limit = 4L * 1024 * 1024)
        logs.add("head", stack = "at ".repeat(40_000))
        val record = logs.page(LogFilter(), null, null, 1).records.single()
        assertTrue(record.truncated)
        assertEquals(LogBuffer.MAX_RECORD_CHARS, record.message.length + record.stack!!.length)
        logs.add("small")
        assertFalse(
            logs
                .page(LogFilter(), null, null, 1)
                .records
                .single()
                .truncated,
        )
    }

    @Test
    fun `continuations follow the cursor and report gaps`() {
        val logs = buffer(limit = 20_000)
        repeat(3) { logs.add("first $it") }
        val first = logs.page(LogFilter(), null, null, 200)
        assertNull(first.gap)
        assertEquals(LogCursor(runId, 3), first.cursor)
        logs.add("fourth")
        val next = logs.page(LogFilter(), first.cursor, null, 200)
        assertEquals(listOf("fourth"), next.records.map { it.message })
        assertNull(next.gap)
        assertEquals(LogCursor(runId, 4), next.cursor)
        // No news: the same cursor comes back.
        assertEquals(next.cursor, logs.page(LogFilter(), next.cursor, null, 200).cursor)

        val otherRun = logs.page(LogFilter(), LogCursor("ff", 2), null, 200)
        assertEquals(LogGap.RESET, otherRun.gap)
        assertEquals(4, otherRun.records.size)
        assertEquals(LogGap.RESET, logs.page(LogFilter(), LogCursor(runId, 99), null, 200).gap)

        repeat(200) { logs.add("filler $it ${"y".repeat(200)}") }
        val evicted = logs.page(LogFilter(), next.cursor, null, 50)
        assertEquals(LogGap.RETENTION, evicted.gap)
        assertEquals("filler 199 ${"y".repeat(200)}", evicted.records.last().message)
    }

    @Test
    fun `pages go forward in limits and back before a cursor`() {
        val logs = buffer()
        repeat(10) { logs.add("m$it") }
        val partial = logs.page(LogFilter(), LogCursor(runId, 0), null, 4)
        assertEquals(listOf("m0", "m1", "m2", "m3"), partial.records.map { it.message })
        assertEquals(LogCursor(runId, 4), partial.cursor)
        val tail = logs.page(LogFilter(), null, null, 3)
        assertEquals(listOf("m7", "m8", "m9"), tail.records.map { it.message })
        assertTrue(tail.hasOlder)
        val older = logs.page(LogFilter(), null, tail.olderCursor, 5)
        assertEquals(listOf("m2", "m3", "m4", "m5", "m6"), older.records.map { it.message })
        val oldest = logs.page(LogFilter(), null, older.olderCursor, 5)
        assertEquals(listOf("m0", "m1"), oldest.records.map { it.message })
        assertFalse(oldest.hasOlder)
        // Paging back stops at a clearing mark given as `after`.
        val bounded = logs.page(LogFilter(), LogCursor(runId, 4), tail.olderCursor, 10)
        assertEquals(listOf("m4", "m5", "m6"), bounded.records.map { it.message })
        assertFalse(bounded.hasOlder)
    }

    @Test
    fun `filters select by severity, text, origin, context and tags`() {
        val logs = buffer()
        logs.add("Timeout reading page", LogLevel.ERROR, LogOrigin.RUNNER, mapOf("source" to "pt.mangaflix"), mapOf("cdn" to "b"))
        logs.add("timeout elsewhere", LogLevel.ERROR, LogOrigin.BACKEND, mapOf("source" to "pt.toonlivre"))
        logs.add("page ok", LogLevel.INFO, LogOrigin.RUNNER, mapOf("source" to "pt.mangaflix"), mapOf("cdn" to "b", "layout" to "webtoon"))
        logs.add("solver up", LogLevel.WARN, LogOrigin.SOLVER)

        fun messages(filter: LogFilter) = logs.page(filter, null, null, 100).records.map { it.message }
        assertEquals(4, messages(LogFilter()).size)
        assertEquals(listOf("Timeout reading page", "timeout elsewhere"), messages(LogFilter(levels = setOf(LogLevel.ERROR))))
        assertEquals(listOf("Timeout reading page", "timeout elsewhere"), messages(LogFilter(text = "TIMEOUT")))
        assertEquals(listOf("solver up"), messages(LogFilter(origins = setOf(LogOrigin.SOLVER))))
        assertEquals(
            listOf("Timeout reading page"),
            messages(LogFilter(levels = setOf(LogLevel.ERROR), context = mapOf("source" to setOf("pt.mangaflix")))),
        )
        assertEquals(listOf("page ok"), messages(LogFilter(tags = mapOf("cdn" to "b", "layout" to "webtoon"))))
    }

    @Test
    fun `the export reads every match after the mark in blocks`() {
        val logs = buffer(limit = 64L * 1024 * 1024)
        repeat(10_000) { logs.add("line $it", if (it % 2 == 0) LogLevel.ERROR else LogLevel.INFO) }
        val all = logs.export(LogFilter(levels = setOf(LogLevel.ERROR)), null).toList()
        assertEquals(5_000, all.size)
        assertEquals("line 9998", all.last().message)
        val afterMark = logs.export(LogFilter(), LogCursor(runId, 9_995)).map { it.message }.toList()
        assertEquals(listOf("line 9995", "line 9996", "line 9997", "line 9998", "line 9999"), afterMark)
        // A mark of another start exports everything; records arriving during the export are not read.
        val iterator = logs.export(LogFilter(), LogCursor("ff", 9_000)).iterator()
        iterator.next()
        logs.add("late")
        assertEquals(9_999, iterator.asSequence().count())
    }

    @Test
    fun `the revision changes with every record and records carry the arrival time`() {
        val logs = buffer()
        assertEquals(0, logs.revision())
        now = 5_000
        logs.add("one")
        assertEquals(1, logs.revision())
        assertEquals(
            5_000,
            logs
                .page(LogFilter(), null, null, 1)
                .records
                .single()
                .at,
        )
    }
}
