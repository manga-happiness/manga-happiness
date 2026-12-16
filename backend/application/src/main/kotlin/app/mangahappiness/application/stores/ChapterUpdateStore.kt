package app.mangahappiness.application.stores

import app.mangahappiness.application.models.ChapterUpdatePosition
import app.mangahappiness.application.models.ChapterUpdateSlice
import app.mangahappiness.application.models.UpcomingRelease
import app.mangahappiness.domain.models.progress.ChapterStatus
import java.time.LocalDate

interface ChapterUpdateStore {
    /** The forecasts of [owner] whose predicted date is [from] or later and before [until]. */
    fun upcomingReleases(
        owner: String,
        from: LocalDate,
        until: LocalDate,
        hideNsfw: Boolean = false,
    ): List<UpcomingRelease>

    fun page(
        owner: String,
        after: ChapterUpdatePosition?,
        limit: Int,
        statuses: Set<ChapterStatus>,
    ): ChapterUpdateSlice
}
