package app.mangahappiness.infrastructure.logging

import app.mangahappiness.application.models.LogFilter
import app.mangahappiness.application.models.LogLevel
import app.mangahappiness.application.models.LogOrigin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import org.slf4j.MDC

class LogBufferAppenderTest {
    private val buffer = LogBuffer(4L * 1024 * 1024)

    private fun <T> attached(block: () -> T): T = LogBufferAppender.attach(buffer).use { block() }

    private fun records(origin: LogOrigin? = null) = buffer.page(LogFilter(origins = setOfNotNull(origin)), null, null, 100).records

    @Test
    fun `a backend exception keeps its stack apart from the message`() {
        attached { LoggerFactory.getLogger("app.mangahappiness.test").error("Download failed", IllegalStateException("boom")) }
        val record = records().last()
        assertEquals(LogOrigin.BACKEND, record.origin)
        assertEquals(LogLevel.ERROR, record.level)
        assertEquals("Download failed", record.message)
        assertTrue(record.stack!!.contains("IllegalStateException: boom"))
        assertNull(record.label)
    }

    @Test
    fun `process loggers carry origin, label, known context and tags in format`() {
        attached {
            MDC.put(LogKeys.PROCESS, "solver-7")
            MDC.put("${LogKeys.CONTEXT_PREFIX}source", "pt.mangaflix")
            MDC.put("${LogKeys.CONTEXT_PREFIX}origin", "runner")
            try {
                LoggerFactory
                    .getLogger(LogKeys.SOLVER_LOGGER)
                    .atWarn()
                    .addKeyValue("${LogKeys.TAG_PREFIX}cdn", "b")
                    .addKeyValue("${LogKeys.TAG_PREFIX}Bad Key", "x")
                    .addKeyValue(LogKeys.TRUNCATED, true)
                    .log("page without image")
            } finally {
                MDC.clear()
            }
        }
        val record = records(LogOrigin.SOLVER).single()
        assertEquals("solver-7", record.label)
        assertEquals(LogLevel.WARN, record.level)
        assertEquals(mapOf("source" to "pt.mangaflix"), record.context)
        assertEquals(mapOf("cdn" to "b"), record.tags)
        assertTrue(record.truncated)
    }

    @Test
    fun `detaching stops the feed`() {
        attached { LoggerFactory.getLogger("app.mangahappiness.test").info("kept") }
        LoggerFactory.getLogger("app.mangahappiness.test").info("not kept")
        assertEquals(listOf("kept"), records().map { it.message }.filter { it == "kept" || it == "not kept" })
    }
}
