package app.mangahappiness.domain.models.tracker

/**
 * One user's connection to one external account. [id] is a public opaque id; the credential itself
 * never belongs to this value. [sendOnRead] and [syncOnOpen] are the connection's own triggers:
 * sending after reading starts enabled, synchronizing on open (both ways) starts disabled.
 * [librarySync] synchronizes the whole personal library periodically, off at first;
 * [librarySyncedAt] is when its last run started.
 */
data class TrackerConnection(
    val id: String,
    val provider: String,
    val accountId: String,
    val accountName: String,
    val state: TrackerConnectionState,
    val sendOnRead: Boolean = true,
    val syncOnOpen: Boolean = false,
    val librarySync: TrackerLibrarySync = TrackerLibrarySync.OFF,
    val librarySyncedAt: Long? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
) {
    init {
        if (id.isBlank() || provider.isBlank() || accountId.isBlank()) throw TrackerRuleViolation(TrackerRuleViolation.INVALID_CONNECTION)
    }
}
