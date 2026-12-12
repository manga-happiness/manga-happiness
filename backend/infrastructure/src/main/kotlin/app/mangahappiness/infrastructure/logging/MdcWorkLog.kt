package app.mangahappiness.infrastructure.logging

import app.mangahappiness.application.WorkLog
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.slf4j.MDC

/** [WorkLog] over slf4j: the context goes to the MDC as `ctx.<key>` and is restored on exit. */
class MdcWorkLog(
    private val logger: Logger = LoggerFactory.getLogger("app.mangahappiness.work"),
) : WorkLog {
    override fun <T> within(
        context: Map<String, String>,
        block: () -> T,
    ): T {
        val previous = context.keys.associateWith { MDC.get(LogKeys.CONTEXT_PREFIX + it) }
        context.forEach { (key, value) -> MDC.put(LogKeys.CONTEXT_PREFIX + key, value) }
        try {
            return block()
        } finally {
            previous.forEach { (key, value) ->
                if (value == null) MDC.remove(LogKeys.CONTEXT_PREFIX + key) else MDC.put(LogKeys.CONTEXT_PREFIX + key, value)
            }
        }
    }

    override fun warn(message: String) = logger.warn(message)

    override fun info(message: String) = logger.info(message)
}
