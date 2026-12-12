package app.mangahappiness.domain.models.tracker

import app.mangahappiness.domain.models.progress.ChapterIdentity

/**
 * What a synchronization with an aggregated counter does: raise the remote counter to [send],
 * mark [markRead] read locally, or nothing. [local] is the integer part of the last chapter of the
 * leading run of read chapters. [ambiguous] numbering changes nothing on either side.
 */
data class AggregateSyncPlan(
    val local: Int,
    val send: Int? = null,
    val markRead: List<ChapterIdentity> = emptyList(),
    val ambiguous: Boolean = false,
)
