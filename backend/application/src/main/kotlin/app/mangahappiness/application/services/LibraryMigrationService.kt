package app.mangahappiness.application.services

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.services.LibraryMigrationBusinessService

/**
 * Explicit migration of a library work to a work found by the catalog search of another installed
 * source. The destination is named by its source and work ids and must still be among the search
 * results kept in the transient catalog; its details are loaded again before the binding changes.
 */
class LibraryMigrationService(
    private val library: LibraryRepository,
    private val installations: SourceInstallationStore,
    private val sources: SourceService,
    private val covers: LibraryCoverService? = null,
    /** Called after a committed migration. */
    private val migrated: () -> Unit = {},
    private val downloads: DownloadedChapterStore? = null,
    /** Deletes a downloaded chapter's files, then its record (`StorageService.deleteDownloaded`). */
    private val deleteDownloaded: (DownloadedChapter) -> Boolean = { false },
    private val log: WorkLog = WorkLog.NONE,
) {
    fun targets(libraryId: String): List<SourceInstallation> {
        val entry = entry(libraryId)
        return installations.installations().filter { LibraryMigrationBusinessService.isEligibleTarget(entry, it) }
    }

    /**
     * Binds [libraryId] to the work [mangaId] of [sourceId]. Without [useSourceTitle],
     * [useSourceDescription] or [useSourceCover] the work keeps what it shows now for that one, also
     * through later refreshes; with them it follows the new source, whatever a person had chosen. A work
     * without a stored cover always takes the new source's. Without [keepDownloads], the downloaded
     * chapters the work had before the migration are deleted after it commits, each file before its
     * record; one that cannot be deleted stays downloaded.
     */
    fun confirm(
        libraryId: String,
        expectedBindingRevision: Long,
        sourceId: String,
        mangaId: String,
        keepDownloads: Boolean = true,
        useSourceTitle: Boolean = true,
        useSourceCover: Boolean = true,
        useSourceDescription: Boolean = true,
    ): LibraryEntry {
        val current = entry(libraryId)
        if (current.bindingRevision != expectedBindingRevision) throw SourceFailure("STALE_LIBRARY_BINDING")
        val target = installations.installation(sourceId)
        if (target == null || !LibraryMigrationBusinessService.isEligibleTarget(current, target)) {
            throw SourceFailure("MIGRATION_TARGET_UNAVAILABLE")
        }
        val manga = sources.selectedManga(sourceId, mangaId) ?: throw SourceFailure("MIGRATION_SELECTION_EXPIRED", true)
        val previous =
            if (keepDownloads) {
                emptyList()
            } else {
                downloads?.ofWork(libraryId, current.binding?.sourceId, current.binding?.mangaId).orEmpty()
            }
        val snapshot = sources.migrationDetails(manga.reference)
        val shown = current.snapshot.details.manga
        val keepCover = !useSourceCover && covers?.stored(libraryId) != null
        val updated =
            library.migrate(
                libraryId,
                expectedBindingRevision,
                snapshot,
                target.revision,
                keptTitle = shown.title.takeUnless { useSourceTitle },
                keptDescription = shown.description.orEmpty().takeUnless { useSourceDescription },
                keepCover = keepCover,
            )
        if (!keepCover) covers?.captureQuietly(updated.libraryId)
        runCatching { migrated() }
        for (chapter in previous) {
            if (runCatching { deleteDownloaded(chapter) }.isFailure) {
                log.within(mapOf("download" to chapter.id)) { log.warn("Downloaded chapter kept after migration") }
            }
        }
        return updated
    }

    private fun entry(id: String): LibraryEntry = library.entryById(id) ?: throw SourceFailure("LIBRARY_NOT_FOUND")
}
