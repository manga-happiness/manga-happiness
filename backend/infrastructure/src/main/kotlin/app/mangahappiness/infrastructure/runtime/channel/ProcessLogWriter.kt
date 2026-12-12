package app.mangahappiness.infrastructure.runtime.channel

import app.mangahappiness.application.models.LogLevel
import app.mangahappiness.infrastructure.logging.LogKeys
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.slf4j.event.Level

/**
 * Writes the stderr records of one process into the backend log: under the logger of its role, at
 * the record's level, with the process [label] and runtime context in the MDC and the source tags
 * as key-value pairs. The label always comes from the backend, never from the line. Called only by
 * the drain thread of that process.
 */
class ProcessLogWriter(
    private val logger: Logger,
    private val label: String,
) : (ProcessLogEntry) -> Unit {
    override fun invoke(entry: ProcessLogEntry) {
        MDC.put(LogKeys.PROCESS, label)
        entry.context.forEach { (key, value) -> MDC.put(LogKeys.CONTEXT_PREFIX + key, value) }
        try {
            var event = logger.atLevel(level(entry.level))
            entry.tags.forEach { (key, value) -> event = event.addKeyValue(LogKeys.TAG_PREFIX + key, value) }
            if (entry.truncated) event = event.addKeyValue(LogKeys.TRUNCATED, true)
            event.log(entry.message)
        } finally {
            MDC.remove(LogKeys.PROCESS)
            entry.context.keys.forEach { MDC.remove(LogKeys.CONTEXT_PREFIX + it) }
        }
    }

    companion object {
        /** The writer of a process of [role] labelled [label]; `verify-package` writes as the runner. */
        fun of(
            role: ProcessRole,
            label: String,
        ): ProcessLogWriter =
            ProcessLogWriter(
                LoggerFactory.getLogger(if (role == ProcessRole.RUNNER) LogKeys.RUNNER_LOGGER else LogKeys.SOLVER_LOGGER),
                label,
            )

        private fun level(level: LogLevel): Level =
            when (level) {
                LogLevel.TRACE -> Level.TRACE
                LogLevel.DEBUG -> Level.DEBUG
                LogLevel.INFO -> Level.INFO
                LogLevel.WARN -> Level.WARN
                LogLevel.ERROR -> Level.ERROR
            }
    }
}
