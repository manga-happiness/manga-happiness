package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.WorkFolder
import app.mangahappiness.domain.models.download.WorkFolderOwner

/**
 * The recorded download folder of each work, at most one per work and never shared, which the
 * database enforces, and the downloaded chapters waiting to be put in it. A chapter waits once: when
 * the server updates from the layout that split the works, and when an admission, a migration, a
 * restore or the choice of a copy leaves it in another folder, in the transaction that does so. Every
 * write is one short transaction; the folders themselves are owned by `WorkFolderFiles`.
 */
interface WorkFolderStore {
    /** Calls [listener] after each commit that leaves chapters waiting. */
    fun onWaiting(listener: () -> Unit)

    /** The downloaded chapters waiting to be looked at, the most recent first. */
    fun waiting(): List<DownloadedChapter>

    /**
     * Takes the downloaded chapters [ids] out of the list, except one whose folder is another by now:
     * its work may have entered the library while it was being moved, and it waits for that one.
     */
    fun settled(ids: Collection<String>)

    /** Takes the downloaded chapter [id], which has nothing to move, out of the list. */
    fun forget(id: String)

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

    /** Records [folder], or returns the one its work already has. Null when its library work is gone. */
    fun create(folder: WorkFolder): WorkFolder?

    /** The name of the library work [libraryId] now, for a folder still to be created. */
    fun title(libraryId: String): String?
}
