package app.mangahappiness.domain.models.imports

/**
 * The confirmation outcome of an item, with its typed [reason] and the downloaded chapter it
 * imported ([jobId], named before downloaded chapters existed).
 */
data class ImportResult(
    val outcome: ImportOutcome,
    val reason: String? = null,
    val jobId: String? = null,
)
