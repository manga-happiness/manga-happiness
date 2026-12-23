package app.mangahappiness.application

import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.WorkFolderOwner
import app.mangahappiness.domain.services.OutputLayoutBusinessService

/** Folder names for outputs whose work has no recorded folder. */
object ChapterFolders {
    /** The folder of [job]'s source work outside the library, from the job alone. */
    fun unregistered(job: DownloadJob): String =
        OutputLayoutBusinessService.folder(job.mangaTitle, WorkFolderOwner.Source(MangaIdentity(job.sourceId, job.mangaId))).name
}
