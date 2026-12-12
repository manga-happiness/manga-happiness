package app.mangahappiness.application.models

/**
 * Why a continuation could not resume right after its cursor: [RESET] when the cursor belongs to
 * another start of the backend, [RETENTION] when the records after it already left the buffer.
 */
enum class LogGap {
    RESET,
    RETENTION,
    ;

    val id: String get() = name.lowercase()
}
