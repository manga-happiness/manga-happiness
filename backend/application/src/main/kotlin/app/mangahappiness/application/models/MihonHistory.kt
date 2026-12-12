package app.mangahappiness.application.models

/** When a chapter (by its upstream [url]) was last read, in epoch milliseconds. */
data class MihonHistory(
    val url: String,
    val lastRead: Long,
)
