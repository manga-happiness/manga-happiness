package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.WorkFolder
import app.mangahappiness.domain.models.download.WorkFolderOwner

/**
 * The recorded download folder of each work, at most one per work and never shared, which the
 * database enforces. Every write is one short transaction; the folders themselves are owned by
 * `WorkFolderFiles`. The renames people ask for are recorded by the transactions that change a
 * work's name, not here.
 */
interface WorkFolderStore {
    /** Advances after each commit that asks for a rename or leaves chapters outside the folder of their work. */
    fun revision(): Long

    /**
     * The work a download of the source work [work] belongs to now: the library work [libraryId]
     * while it exists, else the one bound to [work], else [work] itself, as registration links it.
     */
    fun owner(
        libraryId: String?,
        work: MangaIdentity,
    ): WorkFolderOwner

    fun folder(owner: WorkFolderOwner): WorkFolder?

    fun folders(): List<WorkFolder>

    /** Folders whose rename is still pending. */
    fun pending(): List<WorkFolder>

    /** Records [folder], or returns the one its work already has. Null when its library work is gone. */
    fun create(folder: WorkFolder): WorkFolder?

    /**
     * Finishes the pending rename of [folder]: its target becomes its name. With [movedPaths], every
     * path recorded in the folder (downloaded chapters, candidates and pending removals) follows it
     * in the same transaction; without, the chapters stay recorded where they are and are moved one
     * by one later. False when the folder changed meanwhile.
     */
    fun renamed(
        folder: WorkFolder,
        movedPaths: Boolean,
    ): Boolean

    /** The library works' current names, by library id, for the folders still to be created. */
    fun titles(libraryIds: Collection<String>): Map<String, String>
}
