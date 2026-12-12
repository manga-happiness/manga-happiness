package app.mangahappiness.application.models

/** Process a log record came from. Decided by the backend, never by the content of a line. */
enum class LogOrigin {
    BACKEND,
    RUNNER,
    SOLVER,
    ;

    val id: String get() = name.lowercase()

    companion object {
        fun of(id: String): LogOrigin? = entries.firstOrNull { it.id == id }
    }
}
