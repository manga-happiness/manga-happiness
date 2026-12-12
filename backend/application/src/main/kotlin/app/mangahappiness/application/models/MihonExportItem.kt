package app.mangahappiness.application.models

/**
 * A work of the caller's collection in the export review: whether it goes into the file and, when
 * it does not, why (`NO_UPSTREAM_ID`, `NO_CONVERSION`, `UNBOUND` or `CONVERSION_FAILED`).
 * [chaptersOmitted] counts the chapters the source could not convert.
 */
data class MihonExportItem(
    val libraryId: String,
    val title: String,
    val sourceId: String?,
    val reason: String?,
    val chaptersOmitted: Int = 0,
) {
    val exportable: Boolean get() = reason == null
}
