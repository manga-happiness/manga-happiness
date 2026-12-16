package app.mangahappiness.domain.models.library

/** One chapter check of the whole library ([libraryId] null) or of one work, with how its works ended. */
data class ChapterCheckRun(
    val id: String,
    val origin: DiscoveryOrigin,
    val libraryId: String?,
    val state: CheckRunState,
    val startedAt: Long,
    val finishedAt: Long? = null,
    val counts: ChapterCheckCounts = ChapterCheckCounts(),
)
