package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.catalog.CatalogPart
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.MangaDetails

object CatalogBusinessService {
    fun selectChapters(
        snapshot: CatalogSnapshot,
        currentRevision: String?,
        chapterIds: List<String>,
    ): MangaDetails? {
        if (snapshot.details.sourceRevision != currentRevision) return null
        val chaptersById = snapshot.details.chapters.associateBy { it.reference.id }
        val selected = chapterIds.map { chaptersById[it] ?: return null }
        return snapshot.details.copy(chapters = selected)
    }

    fun mergePartialRefresh(
        previous: CatalogSnapshot,
        updated: MangaDetails,
        part: CatalogPart,
        refreshedAt: Long,
    ): CatalogSnapshot =
        previous.copy(
            details =
                updated.copy(
                    manga = if (part == CatalogPart.CHAPTERS) previous.details.manga else updated.manga,
                    chapters = if (part == CatalogPart.DETAILS) previous.details.chapters else updated.chapters,
                ),
            chaptersObtainedAt = if (part == CatalogPart.DETAILS) previous.chaptersObtainedAt else refreshedAt,
        )
}
