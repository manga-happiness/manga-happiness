package app.mangahappiness.application.services

import app.mangahappiness.application.models.HistoryRecord
import app.mangahappiness.application.models.ReadingHistoryEntry
import app.mangahappiness.application.models.ReadingHistoryResult
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.application.stores.ReadingHistoryStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.domain.services.ReadingProgressBusinessService

class ReadingHistoryService(
    private val history: ReadingHistoryStore,
    private val library: LibraryRepository,
    private val covers: LibraryCoverStore,
    private val progress: ReadingProgressStore,
    private val reading: ReadingProgressService,
    private val changed: (String) -> Unit = {},
) {
    fun page(
        userId: String,
        cursor: String?,
        limit: Int,
    ): ReadingHistoryResult {
        val page = history.page(userId, cursor, limit)
        if (page.entries.isEmpty()) return ReadingHistoryResult(emptyList(), page.nextCursor)
        val ids = page.entries.map { it.libraryId }.toSet()
        val entries = library.entriesById(ids)
        val versions = covers.covers(ids)
        val works = page.entries.mapTo(mutableSetOf()) { MangaIdentity(it.chapter.sourceId, it.chapter.mangaId) }
        val states = progress.works(userId, works).associateBy(ChapterProgress::chapter)
        val readable = reading.chapterReadability(entries.values.toList())
        val result =
            page.entries.mapNotNull { record ->
                val entry = entries[record.libraryId] ?: return@mapNotNull null
                val listed =
                    entry
                        .chapter(record.chapter.chapterId)
                        ?.takeIf { ReadingProgressBusinessService.identity(it.chapter) == record.chapter }
                val saved = states[record.chapter]
                val available = listed?.availableAtSource == true && !listed.superseded
                ReadingHistoryEntry(
                    record.libraryId,
                    entry.snapshot.details.manga.title,
                    versions[record.libraryId]?.version,
                    record.chapter,
                    listed?.chapter?.name ?: record.chapterName,
                    listed?.chapter?.number ?: record.chapterNumber,
                    record.readAt,
                    saved?.state ?: ReadingState.UNREAD,
                    saved?.position,
                    readable(record.chapter, available),
                )
            }
        return ReadingHistoryResult(result, page.nextCursor)
    }

    fun remove(
        userId: String,
        libraryId: String,
    ) {
        if (history.remove(userId, libraryId)) changed(userId)
    }

    fun clear(userId: String) {
        if (history.clear(userId)) changed(userId)
    }

    fun merge(
        userId: String,
        record: HistoryRecord,
    ) {
        if (history.merge(userId, record)) changed(userId)
    }
}
