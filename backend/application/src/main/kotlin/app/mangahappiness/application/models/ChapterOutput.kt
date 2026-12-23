package app.mangahappiness.application.models

/**
 * A promoted final output: its path relative to the download folder (`library/…`), counts and size, and
 * the work name its `ComicInfo.xml` was written with ([series]).
 */
data class ChapterOutput(
    val path: String,
    val sourcePageCount: Int,
    val outputFileCount: Int,
    val warning: String? = null,
    val bytes: Long = 0,
    val series: String? = null,
)
