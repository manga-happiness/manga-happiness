package app.mangahappiness.application.ports

import app.mangahappiness.application.models.WorkFolderPlacement
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.WorkFolder
import app.mangahappiness.domain.models.download.WorkFolderOwner
import app.mangahappiness.domain.services.OutputLayoutBusinessService

/** Gives each output the folder of its work, kept from being renamed until the placement is closed. */
fun interface WorkFolderPlaces {
    /**
     * The folder of the source work [work], or of the library work [libraryId] when it has one; [title]
     * names it when none is recorded yet.
     */
    fun place(
        libraryId: String?,
        work: MangaIdentity,
        title: String,
    ): WorkFolderPlacement

    companion object {
        /** Folders named from the arguments alone, without a record (tests and compositions without a database). */
        val UNRECORDED =
            WorkFolderPlaces { libraryId, work, title ->
                val owner = libraryId?.let(WorkFolderOwner::Library) ?: WorkFolderOwner.Source(work)
                WorkFolderPlacement(WorkFolder(owner, OutputLayoutBusinessService.folder(title, owner).name, title)) {}
            }
    }
}
