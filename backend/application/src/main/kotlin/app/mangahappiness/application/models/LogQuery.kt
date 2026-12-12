package app.mangahappiness.application.models

/**
 * A log query as the screen sends it, before validation: severity and origin ids, the message
 * text, runtime context pairs `key:value`, source tags `key=value` separated by spaces, the
 * opaque cursors and the page size.
 */
data class LogQuery(
    val levels: List<String> = emptyList(),
    val text: String? = null,
    val origins: List<String> = emptyList(),
    val context: List<String> = emptyList(),
    val tags: String? = null,
    val after: String? = null,
    val before: String? = null,
    val limit: Int? = null,
)
