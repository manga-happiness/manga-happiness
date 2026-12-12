package app.mangahappiness.domain.models.maintenance

/**
 * A bulk maintenance of downloaded chapters doing [task]. Its chapters ([total]) are fixed when it
 * starts; [converted], [already] and [failed] count the finished ones and [remaining] the rest, so
 * the four always add up to [total]. [categoryIds] are the server categories chosen (empty for every
 * downloaded chapter), kept for display only. [revision] grows with every change of any run of any
 * kind, so a newer run always has a greater revision than every run before it.
 */
data class ChapterMaintenanceRun(
    val id: String,
    val task: ChapterMaintenanceTask,
    val categoryIds: List<String>,
    val state: ChapterMaintenanceState,
    val total: Int,
    val converted: Int,
    val already: Int,
    val failed: Int,
    val revision: Long,
    val startedAt: Long,
    val finishedAt: Long? = null,
    /** The public id of the administrator who started it, when known. */
    val requestedBy: String? = null,
) {
    init {
        require(id.isNotBlank())
        require(converted >= 0 && already >= 0 && failed >= 0 && converted + already + failed <= total) { "Invalid maintenance counts" }
        require(revision > 0)
        require((finishedAt == null) == state.active) { "Only a finished run has an end" }
    }

    /** The kind of maintenance, derived from [task]. */
    val kind: ChapterMaintenanceKind get() = task.kind

    /** The chapters not processed yet. */
    val remaining: Int get() = total - converted - already - failed
}
