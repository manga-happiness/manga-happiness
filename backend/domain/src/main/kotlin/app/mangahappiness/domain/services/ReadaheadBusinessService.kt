package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.catalog.Chapter

object ReadaheadBusinessService {
    fun candidates(
        chapters: List<Chapter>,
        currentId: String,
        count: Int,
        read: Set<String>,
        unavailable: Set<String>,
    ): List<Chapter> {
        val ordered = ReaderChapterOrderBusinessService.ordered(chapters)
        val current = ordered.indexOfFirst { it.reference.id == currentId }
        if (current < 0) return emptyList()
        return ordered.drop(current + 1).take(count).filterNot { it.reference.id in read || it.reference.id in unavailable }
    }
}
