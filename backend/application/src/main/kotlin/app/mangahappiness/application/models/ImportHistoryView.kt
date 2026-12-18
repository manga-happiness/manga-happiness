package app.mangahappiness.application.models

/** One page of the history of imports, newest finished first, with how many it holds. */
data class ImportHistoryView(
    val batches: List<ImportBatchView>,
    val total: Int,
)
