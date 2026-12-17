package app.mangahappiness.application.stores

import app.mangahappiness.application.models.DueLibrarySync
import app.mangahappiness.application.models.StoredTrackerConnection
import app.mangahappiness.application.models.TrackerAccount
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.domain.models.tracker.TrackerConnection
import app.mangahappiness.domain.models.tracker.TrackerConnectionState
import app.mangahappiness.domain.models.tracker.TrackerLibrarySync

/**
 * Tracker connections of each user, keyed by the user's public id, with their credential encrypted
 * in the same row. Rows, and so credentials, go away with their user.
 */
interface TrackerConnectionStore {
    fun connections(userId: String): List<TrackerConnection>

    fun find(
        userId: String,
        connectionId: String,
    ): StoredTrackerConnection?

    /** The user's connection to this external account, used to renew instead of duplicating it. */
    fun byAccount(
        userId: String,
        provider: String,
        accountId: String,
    ): StoredTrackerConnection?

    fun create(
        userId: String,
        provider: String,
        account: TrackerAccount,
        credentials: TrackerCredentials,
    ): TrackerConnection

    /** Stores a new credential of the same account and marks the connection connected. */
    fun renew(
        userId: String,
        connectionId: String,
        account: TrackerAccount,
        credentials: TrackerCredentials,
    ): TrackerConnection

    /** Replaces the credential after a refresh, keeping the connection state. */
    fun saveCredentials(
        connectionId: String,
        credentials: TrackerCredentials,
    )

    fun updateTriggers(
        userId: String,
        connectionId: String,
        sendOnRead: Boolean,
        syncOnOpen: Boolean,
        librarySync: TrackerLibrarySync,
    ): TrackerConnection

    /**
     * Connected connections of enabled users whose periodic library synchronization is on and due
     * at [now]: never run, or last started a whole period ago. Oldest first.
     */
    fun dueLibrarySyncs(now: Long): List<DueLibrarySync>

    /** Records that a library synchronization of the connection started at [at]. */
    fun markLibrarySynced(
        connectionId: String,
        at: Long,
    )

    fun markState(
        connectionId: String,
        state: TrackerConnectionState,
    )

    /** Deletes the connection, its credential and everything that depends on it; false when it did not exist. */
    fun delete(
        userId: String,
        connectionId: String,
    ): Boolean
}
