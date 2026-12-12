package app.mangahappiness.application.models

/**
 * What a log query keeps. Empty sets and a blank [text] do not filter. [text] is contained in the
 * message ignoring case; [context] keeps records whose runtime context has, for every key, one of
 * the listed values; [tags] keeps records whose source tags carry every pair.
 */
data class LogFilter(
    val levels: Set<LogLevel> = emptySet(),
    val text: String = "",
    val origins: Set<LogOrigin> = emptySet(),
    val context: Map<String, Set<String>> = emptyMap(),
    val tags: Map<String, String> = emptyMap(),
) {
    fun matches(record: LogRecord): Boolean =
        (levels.isEmpty() || record.level in levels) &&
            (origins.isEmpty() || record.origin in origins) &&
            (text.isEmpty() || record.message.contains(text, ignoreCase = true)) &&
            context.all { (key, values) -> record.context[key] in values } &&
            tags.all { (key, value) -> record.tags[key] == value }
}
