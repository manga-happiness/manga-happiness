package app.mangahappiness.domain.models.library

/** One chapter check, what it covers ([libraryId] names the work of a [CheckRunScope.WORK] run) and how its works ended. */
data class ChapterCheckRun(
    val id: String,
    val origin: DiscoveryOrigin,
    val libraryId: String?,
    val state: CheckRunState,
    val startedAt: Long,
    val finishedAt: Long? = null,
    val counts: ChapterCheckCounts = ChapterCheckCounts(),
    val scope: CheckRunScope = CheckRunScope.LIBRARY,
)
