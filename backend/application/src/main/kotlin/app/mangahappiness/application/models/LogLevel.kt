package app.mangahappiness.application.models

/** Severity of a log record, lowest first; [id] is its lowercase wire name. */
enum class LogLevel {
    TRACE,
    DEBUG,
    INFO,
    WARN,
    ERROR,
    ;

    val id: String get() = name.lowercase()

    companion object {
        fun of(id: String): LogLevel? = entries.firstOrNull { it.id == id }
    }
}
