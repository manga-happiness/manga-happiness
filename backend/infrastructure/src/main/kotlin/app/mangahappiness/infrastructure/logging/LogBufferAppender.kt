package app.mangahappiness.infrastructure.logging

import app.mangahappiness.application.models.LogFields
import app.mangahappiness.application.models.LogLevel
import app.mangahappiness.application.models.LogOrigin
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.UnsynchronizedAppenderBase
import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Feeds every event of the logger it is attached to into [buffer]. The origin comes from the
 * logger name ([LogKeys.RUNNER_LOGGER], [LogKeys.SOLVER_LOGGER], else the backend), the label and
 * runtime context from the MDC and the source tags from key-value pairs. Unknown context keys and
 * tags out of format are dropped. It never logs: a failure loses that one record.
 */
class LogBufferAppender(
    private val buffer: LogBuffer,
) : UnsynchronizedAppenderBase<ILoggingEvent>() {
    override fun append(event: ILoggingEvent) {
        try {
            val mdc = event.mdcPropertyMap.orEmpty()
            val context =
                mdc.entries
                    .asSequence()
                    .filter { (key, value) ->
                        key.startsWith(LogKeys.CONTEXT_PREFIX) &&
                            key.removePrefix(LogKeys.CONTEXT_PREFIX) in LogFields.CONTEXT_KEYS &&
                            value != null &&
                            LogFields.isContextValue(value)
                    }.associate { (key, value) -> key.removePrefix(LogKeys.CONTEXT_PREFIX) to value }
                    .toSortedMap()
            var truncated = false
            val tags = linkedMapOf<String, String>()
            for (pair in event.keyValuePairs.orEmpty()) {
                val key = pair.key ?: continue
                if (key == LogKeys.TRUNCATED) {
                    truncated = pair.value == true || pair.value == "true"
                    continue
                }
                val tag = key.takeIf { it.startsWith(LogKeys.TAG_PREFIX) }?.removePrefix(LogKeys.TAG_PREFIX) ?: continue
                val value = pair.value?.toString() ?: continue
                if (tags.size < LogFields.TAGS_MAX && LogFields.isTagKey(tag) && LogFields.isTagValue(value)) tags.putIfAbsent(tag, value)
            }
            buffer.append(
                level = level(event.level),
                origin = origin(event.loggerName),
                label = mdc[LogKeys.PROCESS]?.takeIf { it.isNotBlank() }?.take(MAX_LABEL),
                logger = event.loggerName.orEmpty().take(MAX_LOGGER),
                message = event.formattedMessage.orEmpty(),
                stack = event.throwableProxy?.let(ThrowableProxyUtil::asString),
                context = context,
                tags = tags,
                truncated = truncated,
            )
        } catch (_: RuntimeException) {
            // Logging must never fail the caller, nor log about itself.
        }
    }

    companion object {
        private const val MAX_LABEL = 64
        private const val MAX_LOGGER = 256

        fun level(level: Level): LogLevel =
            when {
                level.isGreaterOrEqual(Level.ERROR) -> LogLevel.ERROR
                level.isGreaterOrEqual(Level.WARN) -> LogLevel.WARN
                level.isGreaterOrEqual(Level.INFO) -> LogLevel.INFO
                level.isGreaterOrEqual(Level.DEBUG) -> LogLevel.DEBUG
                else -> LogLevel.TRACE
            }

        fun origin(logger: String?): LogOrigin =
            when {
                logger == null -> LogOrigin.BACKEND
                logger == LogKeys.RUNNER_LOGGER || logger.startsWith("${LogKeys.RUNNER_LOGGER}.") -> LogOrigin.RUNNER
                logger == LogKeys.SOLVER_LOGGER || logger.startsWith("${LogKeys.SOLVER_LOGGER}.") -> LogOrigin.SOLVER
                else -> LogOrigin.BACKEND
            }

        /**
         * Attaches an appender of [buffer] to the root logger when logback is the slf4j backend and
         * returns the handle that detaches it; without logback nothing is attached.
         */
        fun attach(buffer: LogBuffer): AutoCloseable {
            val context = LoggerFactory.getILoggerFactory() as? LoggerContext ?: return AutoCloseable {}
            val appender =
                LogBufferAppender(buffer).apply {
                    this.context = context
                    name = "LOG_BUFFER"
                    start()
                }
            val root = context.getLogger(Logger.ROOT_LOGGER_NAME)
            root.addAppender(appender)
            return AutoCloseable {
                root.detachAppender(appender)
                appender.stop()
            }
        }
    }
}
