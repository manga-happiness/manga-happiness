package app.mangahappiness.application.services

import app.mangahappiness.application.QueueFailure
import app.mangahappiness.domain.models.catalog.MangaDetails

interface SelectionService {
    fun librarySelection(
        libraryId: String,
        expectedBindingRevision: Long,
        chapterIds: List<String>,
    ): MangaDetails = throw QueueFailure("LIBRARY_NOT_FOUND")

    fun selection(
        sourceId: String,
        mangaId: String,
        chapterIds: List<String>,
    ): MangaDetails
}
