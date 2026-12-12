package app.mangahappiness.application.models

/**
 * Records of one log query in arrival order. [cursor] continues after this page, [olderCursor]
 * pages back before its first record (null when nothing older can match). [gap] says the query
 * could not continue from its cursor and answered the most recent records instead.
 */
data class LogPage(
    val records: List<LogRecord>,
    val cursor: LogCursor,
    val olderCursor: LogCursor?,
    val hasOlder: Boolean,
    val gap: LogGap?,
)
