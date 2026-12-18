package app.mangahappiness.application.models

/**
 * The drafts of one user, newest first, with the space they take ([space]) next to the limit every
 * pending import shares ([maxPendingBytes]).
 */
data class ImportDraftsView(
    val drafts: List<ImportBatchView>,
    val space: ImportPendingSpace,
    val maxPendingBytes: Long,
)
