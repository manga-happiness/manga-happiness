package app.mangahappiness.application.models

/**
 * One record of the log buffer. [sequence] orders records by arrival within one start of the
 * backend ([at] is the arrival time); [context] is the runtime context (known keys only) and
 * [tags] the free tags of a source. [truncated] marks a record cut to the buffer's record limit.
 */
data class LogRecord(
    val sequence: Long,
    val at: Long,
    val level: LogLevel,
    val origin: LogOrigin,
    val label: String?,
    val logger: String,
    val message: String,
    val stack: String?,
    val context: Map<String, String>,
    val tags: Map<String, String>,
    val truncated: Boolean,
)
