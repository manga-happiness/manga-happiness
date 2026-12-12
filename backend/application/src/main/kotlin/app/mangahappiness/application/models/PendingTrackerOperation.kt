package app.mangahappiness.application.models

import app.mangahappiness.domain.models.tracker.TrackerWorkKey

/**
 * A queued send with what its delivery needs to check that it still applies. A raise brings the
 * remote counter up to [targetChapters]; a [cap] brings it down to it, only while the remote counter
 * is at most [bound] (any counter when null). A [manual] send comes from the user's own action and
 * is delivered even when "send after reading" is off.
 */
data class PendingTrackerOperation(
    val id: Int,
    val userId: String,
    val connectionId: String,
    val linkId: String,
    val linkRevision: Long,
    val work: TrackerWorkKey,
    val remoteId: String,
    val targetChapters: Int,
    val attempts: Int,
    val cap: Boolean = false,
    val bound: Int? = null,
    val manual: Boolean = false,
)
