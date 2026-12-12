package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.library.AutomaticDownloadSettings
import app.mangahappiness.domain.models.library.AutomaticRemovalSettings
import app.mangahappiness.domain.models.library.ChapterDiscovery
import app.mangahappiness.domain.models.library.DiscoveryOutcome
import app.mangahappiness.domain.models.library.ReadaheadSettings
import app.mangahappiness.domain.models.progress.ChapterIdentity

/** Automatic download and removal settings and the discoveries the automatic download handles. */
interface LibraryAutomationStore {
    fun downloadSettings(): AutomaticDownloadSettings

    fun saveDownloadSettings(value: AutomaticDownloadSettings): AutomaticDownloadSettings

    fun readaheadSettings(): ReadaheadSettings

    fun saveReadaheadSettings(value: ReadaheadSettings): ReadaheadSettings

    fun removalSettings(): AutomaticRemovalSettings

    /** Unknown user IDs fail with `USER_NOT_FOUND`. */
    fun saveRemovalSettings(value: AutomaticRemovalSettings): AutomaticRemovalSettings

    /**
     * Turns the removal after reading off with `USER_LIST_EMPTY` when its user list became empty,
     * as after removing its last user; returns whether it did.
     */
    fun disableRemovalWithoutUsers(): Boolean

    /** Records a removal left pending by [userId]'s reading, or touches it again. */
    fun addPendingRemoval(
        userId: String,
        chapter: ChapterIdentity,
        at: Long,
    )

    /** Touches every pending removal of [userId], as reading activity that delays them. */
    fun touchPendingRemovals(
        userId: String,
        at: Long,
    )

    /** Cancels a pending removal, as when the reader opens its chapter again. */
    fun cancelPendingRemoval(
        userId: String,
        chapter: ChapterIdentity,
    )

    /** Takes (returns and deletes) the pending removals of [userId]. */
    fun takePendingRemovals(userId: String): List<ChapterIdentity>

    /** The users with a pending removal untouched since before [before]. */
    fun idleRemovalUsers(before: Long): Set<String>

    /** One discovery with its chapters, handled or not. */
    fun discovery(id: String): ChapterDiscovery?

    /** Discoveries the automatic download has not handled yet, oldest first. */
    fun pendingDiscoveries(): List<ChapterDiscovery>

    /** Records what happened to each chapter of a discovery and marks it handled, in one transaction. */
    fun handled(
        discoveryId: String,
        outcomes: Map<String, Pair<DiscoveryOutcome, String?>>,
    )
}
