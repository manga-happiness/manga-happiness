package app.mangahappiness.application.repositories

import app.mangahappiness.application.models.LibraryCandidate
import app.mangahappiness.application.models.SnapshotRefresh
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.library.LibraryEntry

interface LibraryRepository {
    fun library(): List<LibraryEntry>

    fun candidates(): List<LibraryCandidate>

    fun entriesById(libraryIds: Collection<String>): Map<String, LibraryEntry>

    fun entriesByWork(works: Set<MangaIdentity>): Map<MangaIdentity, LibraryEntry>

    fun entry(identity: MangaIdentity): LibraryEntry?

    fun entryById(libraryId: String): LibraryEntry?

    fun resolve(
        sourceSegment: String,
        idSegment: String,
    ): LibraryEntry?

    fun removeById(libraryId: String)

    /**
     * Binds [libraryId] to the work of [snapshot]. With [keptTitle] the work keeps that title instead
     * of the source's, in this snapshot and every later one, until a migration without it.
     */
    fun migrate(
        libraryId: String,
        expectedBindingRevision: Long,
        snapshot: CatalogSnapshot,
        targetInstallationRevision: String,
        keptTitle: String? = null,
    ): LibraryEntry

    /** Idempotent insert: an existing membership and its revision are preserved. */
    fun add(snapshot: CatalogSnapshot): LibraryEntry

    fun remove(identity: MangaIdentity)

    /** Must never recreate a removed membership or update a later reinsertion. */
    fun updateSnapshot(
        identity: MangaIdentity,
        membershipRevision: String,
        snapshot: CatalogSnapshot,
    ): Boolean = refreshSnapshot(identity, membershipRevision, snapshot).published

    /**
     * Stores a refreshed snapshot and merges its chapters into the durable list in the same
     * transaction, recording the chapters it discovered with their [origin] and check [runId].
     * Must never recreate a removed membership or update a later reinsertion.
     */
    fun refreshSnapshot(
        identity: MangaIdentity,
        membershipRevision: String,
        snapshot: CatalogSnapshot,
        origin: DiscoveryOrigin = DiscoveryOrigin.MANUAL,
        runId: String? = null,
    ): SnapshotRefresh
}
