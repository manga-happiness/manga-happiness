package app.mangahappiness.domain.models.maintenance

/**
 * One downloaded chapter fixed in a maintenance run when it started, at [position] in processing
 * order. [code] is the stable error code of a [ChapterMaintenanceOutcome.FAILED] item, null otherwise.
 */
data class ChapterMaintenanceItem(
    val downloadId: String,
    val position: Int,
    val outcome: ChapterMaintenanceOutcome,
    val code: String? = null,
) {
    init {
        require(position >= 0)
        require((code != null) == (outcome == ChapterMaintenanceOutcome.FAILED)) { "Only a failed item has a code" }
    }
}
