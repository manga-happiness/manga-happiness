package app.mangahappiness.application.services

import app.mangahappiness.application.models.ChapterUpdatePage
import app.mangahappiness.application.models.InvalidChapterUpdateQuery
import app.mangahappiness.application.models.StatusFilter
import app.mangahappiness.application.models.UpcomingRelease
import app.mangahappiness.application.stores.ChapterUpdateStore
import app.mangahappiness.domain.models.progress.ChapterStatus
import java.time.LocalDate
import java.time.temporal.ChronoUnit

class ChapterUpdateService(
    private val store: ChapterUpdateStore,
    private val covers: LibraryCoverService,
    private val management: ManagementService,
) {
    private val cursor = ChapterUpdateCursor()

    fun upcomingReleases(
        owner: String,
        from: LocalDate,
        until: LocalDate,
        statuses: Set<ChapterStatus>,
        hideNsfw: Boolean,
    ): List<UpcomingRelease> {
        if (!from.isBefore(until) || ChronoUnit.DAYS.between(from, until) > MAX_CALENDAR_DAYS) {
            throw InvalidChapterUpdateQuery()
        }
        val candidates = store.upcomingReleases(owner, from, until, hideNsfw)
        val matching = management.matchingLibraryIds(candidates.map { it.libraryId }, StatusFilter(owner, statuses))
        val forecasts = candidates.filter { it.libraryId in matching }
        val stored = covers.stored(forecasts.map { it.libraryId })
        return forecasts.map { item ->
            item.copy(coverUrl = management.libraryCoverUrl(item.libraryId, hasSourceCover = false, stored[item.libraryId]))
        }
    }

    fun page(
        owner: String,
        token: String?,
        limit: Int,
        statuses: Set<ChapterStatus>,
    ): ChapterUpdatePage {
        if (limit !in 1..100) throw InvalidChapterUpdateQuery()
        val after = token?.let { cursor.decode(owner, it) ?: throw InvalidChapterUpdateQuery() }
        val page = store.page(owner, after, limit, statuses)
        val stored = covers.stored(page.items.map { it.libraryId }.distinct())
        val items =
            page.items.map { item ->
                item.copy(coverUrl = management.libraryCoverUrl(item.libraryId, hasSourceCover = false, stored[item.libraryId]))
            }
        return ChapterUpdatePage(items, page.next?.let { cursor.encode(owner, it) })
    }

    private companion object {
        const val MAX_CALENDAR_DAYS = 65L
    }
}
