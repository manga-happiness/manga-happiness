package app.mangahappiness.application.models

/** A promoted final output: its path relative to the download folder (`library/…`), counts and size. */
data class ChapterOutput(
    val path: String,
    val sourcePageCount: Int,
    val outputFileCount: Int,
    val warning: String? = null,
    val bytes: Long = 0,
)
