package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.download.DownloadJob

interface ServerWorkRemovalStore {
    /** Stops admission and marks unfinished downloads cancelled before any file is deleted. */
    fun begin(libraryId: String): List<DownloadJob>?

    /** Deletes jobs, local progress and the server work together after the files have gone. */
    fun finish(
        libraryId: String,
        cleanedJobIds: Set<String>,
    )
}
