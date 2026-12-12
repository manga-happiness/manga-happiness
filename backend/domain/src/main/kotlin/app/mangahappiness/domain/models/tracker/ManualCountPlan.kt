package app.mangahappiness.domain.models.tracker

import app.mangahappiness.domain.models.progress.ChapterIdentity

/**
 * What a counter set by hand in the tracker changes locally: numbered chapters up to it become
 * read and read numbered chapters after it become unread. Chapters without a number are left alone.
 */
data class ManualCountPlan(
    val markRead: List<ChapterIdentity>,
    val markUnread: List<ChapterIdentity>,
)
