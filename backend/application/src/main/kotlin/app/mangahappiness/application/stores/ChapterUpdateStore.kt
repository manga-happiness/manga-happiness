package app.mangahappiness.application.stores

import app.mangahappiness.application.models.ChapterUpdatePosition
import app.mangahappiness.application.models.ChapterUpdateSlice
import app.mangahappiness.application.models.UpcomingRelease
import app.mangahappiness.domain.models.progress.ChapterStatus

interface ChapterUpdateStore {
    fun upcomingReleases(
        owner: String,
        from: Long,
        until: Long,
        hideNsfw: Boolean = false,
    ): List<UpcomingRelease>

    fun page(
        owner: String,
        after: ChapterUpdatePosition?,
        limit: Int,
        statuses: Set<ChapterStatus>,
    ): ChapterUpdateSlice
}
