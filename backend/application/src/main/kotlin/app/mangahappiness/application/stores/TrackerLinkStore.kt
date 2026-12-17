package app.mangahappiness.application.stores

import app.mangahappiness.application.models.PendingTrackerOperation
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.domain.models.tracker.TrackerLink
import app.mangahappiness.domain.models.tracker.TrackerWorkKey

/**
 * Work links and the sends waiting for them, owned by the user of the connection. Links go away
 * with their connection (and so with their user), and their sends with them.
 */
interface TrackerLinkStore {
    fun links(
        userId: String,
        work: TrackerWorkKey,
    ): List<TrackerLink>

    /** The links of the user's connection that join works of the server library, oldest first. */
    fun libraryLinks(
        userId: String,
        connectionId: String,
    ): List<TrackerLink>

    /** Creates or replaces the link of [work] through [connectionId]; a replacement drops its pending send. */
    fun save(
        userId: String,
        connectionId: String,
        work: TrackerWorkKey,
        remote: TrackerWork,
    ): TrackerLink

    fun delete(
        userId: String,
        connectionId: String,
        work: TrackerWorkKey,
    ): Boolean

    /** Records the remote counter seen and the error of the last exchange, if any. */
    fun recordSync(
        linkId: String,
        remoteProgress: Int?,
        error: String?,
    )

    /**
     * Queues a send for the link, due at [now] (see [PendingTrackerOperation] for [cap], [bound] and
     * [manual]). A send of the other kind replaces the queued one, since the latest manual intent
     * wins. Raises keep the highest target and stay manual when either was. A cap whose [bound] is the
     * queued cap's target continues it (unread 188, then 187) and keeps its bound; an unbounded cap
     * replaces it; any other cap could no longer apply once the queued one is delivered and is ignored.
     */
    fun enqueue(
        linkId: String,
        linkRevision: Long,
        target: Int,
        now: Long,
        cap: Boolean = false,
        bound: Int? = null,
        manual: Boolean = false,
    )

    /** The send waiting for the link, if any, whether due or waiting to be retried. */
    fun pendingOperation(linkId: String): PendingTrackerOperation?

    /** Sends due at [now], oldest first. */
    fun dueOperations(
        now: Long,
        limit: Int,
    ): List<PendingTrackerOperation>

    /** Current revision of a link, or null when it no longer exists. */
    fun linkRevision(linkId: String): Long?

    fun finishOperation(operationId: Int)

    /** Drops the send waiting for the link, if any, so a manual edit is not overwritten later. */
    fun dropOperation(linkId: String)

    fun retryOperation(
        operationId: Int,
        attempts: Int,
        nextAttemptAt: Long,
        error: String,
    )
}
