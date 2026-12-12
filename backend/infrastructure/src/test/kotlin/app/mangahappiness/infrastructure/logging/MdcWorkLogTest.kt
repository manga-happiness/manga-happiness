package app.mangahappiness.infrastructure.logging

import app.mangahappiness.application.models.LogFilter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import java.util.concurrent.Executors

class MdcWorkLogTest {
    @Test
    fun `context reaches the records of its scope and never the next task of the same thread`() {
        val buffer = LogBuffer(1024L * 1024)
        val log = MdcWorkLog()
        val other = LoggerFactory.getLogger("app.mangahappiness.test.work")
        val pool = Executors.newSingleThreadExecutor()
        try {
            LogBufferAppender.attach(buffer).use {
                pool
                    .submit {
                        log.within(mapOf("source" to "pt.a", "check" to "run-1")) {
                            log.within(mapOf("job" to "job-1")) { log.warn("inner") }
                            other.info("outer")
                        }
                    }.get()
                pool.submit { other.info("next task") }.get()
            }
        } finally {
            pool.shutdownNow()
        }
        val records = buffer.page(LogFilter(), null, null, 100).records.associateBy { it.message }
        assertEquals(mapOf("check" to "run-1", "job" to "job-1", "source" to "pt.a"), records.getValue("inner").context)
        assertEquals(mapOf("check" to "run-1", "source" to "pt.a"), records.getValue("outer").context)
        assertEquals(emptyMap<String, String>(), records.getValue("next task").context)
    }
}
