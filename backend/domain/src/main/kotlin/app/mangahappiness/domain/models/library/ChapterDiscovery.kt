package app.mangahappiness.domain.models.library

import app.mangahappiness.domain.models.catalog.Chapter

/** New chapters found by one refresh of one library work. */
data class ChapterDiscovery(
    val id: String,
    val libraryId: String,
    val origin: DiscoveryOrigin,
    val runId: String?,
    val discoveredAt: Long,
    val chapters: List<Chapter>,
)
