package app.mangahappiness.application.models

/**
 * What an output rewrite did. Without [changed] (every image kept and the manifest untouched) the
 * output was not rewritten at all. [replacedFiles] counts the images replaced; [previousBytes] and
 * [bytes] are the output's size before and after (equal when nothing changed).
 */
data class OutputRewriteResult(
    val changed: Boolean,
    val replacedFiles: Int,
    val previousBytes: Long,
    val bytes: Long,
)
