package app.mangahappiness.application.services

import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.LibraryAutomationStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.library.AutomaticRemovalSettings
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.library.RemovalMode
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.services.ChapterKeyBusinessService
import app.mangahappiness.domain.services.DownloadedChapterBusinessService
import app.mangahappiness.domain.services.ReaderChapterOrderBusinessService
import app.mangahappiness.domain.services.ReadingProgressBusinessService

/**
 * Removes the files of downloaded chapters of library works by the rules curators configure. A
 * manual read mark removes at once; a reading completion leaves the candidate pending until the
 * reader closes or goes idle, and opening the candidate again cancels it. Only the downloaded
 * chapter of the chapter key (of any version) loses its files, then its record; chapters, progress,
 * download history and discoveries stay. [remove] deletes one downloaded chapter's files and record
 * holding that chapter's `DownloadedChapterGuard` (`StorageService.deleteDownloaded`), so a removal
 * waits for an output rewrite in its swap and a rewrite never swaps an output in after its removal.
 */
class AutomaticRemovalService(
    private val store: LibraryAutomationStore,
    private val library: LibraryRepository,
    private val progress: ReadingProgressStore,
    private val queue: QueueStore,
    private val downloads: DownloadedChapterStore,
    private val categories: CategoryStore,
    private val remove: (DownloadedChapter) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val idleMillis: Long = 30 * 60_000L,
) {
    fun settings(): AutomaticRemovalSettings = store.removalSettings()

    fun saveSettings(value: AutomaticRemovalSettings): AutomaticRemovalSettings = store.saveRemovalSettings(value)

    /** After a user was removed: an emptied user list turns the rule off. */
    fun userRemoved() {
        store.disableRemovalWithoutUsers()
    }

    /** Chapters a user marked read by hand, or a tracker synchronization did ([fromTracker]). */
    fun markedRead(
        userId: String,
        chapters: List<ChapterIdentity>,
        fromTracker: Boolean = false,
    ) {
        val settings = store.removalSettings()
        if (!settings.afterMarkedRead || (fromTracker && !settings.trackerMayRemove)) return
        chapters.forEach { removeIfAllowed(it, settings, requireListedReaders = false) }
    }

    /** A user finished [chapter] in the reader: the chapter at the configured offset becomes pending. */
    @Synchronized
    fun completed(
        userId: String,
        chapter: ChapterIdentity,
    ) {
        val settings = store.removalSettings()
        if (settings.afterReading != RemovalMode.USERS || userId !in settings.users) return
        val entry = entry(chapter) ?: return
        val ordered =
            ReaderChapterOrderBusinessService
                .ordered(
                    entry.snapshot.details.chapters,
                ).map(ReadingProgressBusinessService::identity)
        val position = ordered.indexOf(chapter)
        if (position < 0) return
        val candidate = ordered.getOrNull(position - settings.offset) ?: return
        store.addPendingRemoval(userId, candidate, now())
    }

    /** The reader opened [chapter]: a removal pending for it is cancelled. */
    fun opened(
        userId: String,
        chapter: ChapterIdentity,
    ) = store.cancelPendingRemoval(userId, chapter)

    /**
     * The OPDS stream served a page of [chapter]: a removal pending for that chapter is cancelled,
     * and the other pending removals of [userId] wait again for the idle time, since there is no
     * reader to close.
     */
    fun streamed(
        userId: String,
        chapter: ChapterIdentity,
    ) {
        store.cancelPendingRemoval(userId, chapter)
        store.touchPendingRemovals(userId, now())
    }

    /** The reader closed: the removals its reading left pending run now. */
    @Synchronized
    fun readingClosed(userId: String) {
        val pending = store.takePendingRemovals(userId)
        if (pending.isEmpty()) return
        val settings = store.removalSettings()
        if (settings.afterReading != RemovalMode.USERS) return
        pending.forEach { removeIfAllowed(it, settings, requireListedReaders = true) }
    }

    /** Runs the pending removals of readings idle for longer than the idle time. */
    fun tick() {
        store.idleRemovalUsers(now() - idleMillis).forEach(::readingClosed)
    }

    private fun removeIfAllowed(
        chapter: ChapterIdentity,
        settings: AutomaticRemovalSettings,
        requireListedReaders: Boolean,
    ) {
        val entry = entry(chapter) ?: return
        if (!categories.rule(CategoryUse.REMOVAL.key).admits(categories.categoriesOf(entry.libraryId))) return
        val listed = entry.chapter(chapter.chapterId) ?: return
        // A local chapter's download is its only copy: the source can never give it back.
        if (listed.local) return
        if ((!listed.availableAtSource || listed.superseded) && !settings.removeUnavailable) return
        if (requireListedReaders && settings.users.any { progress.chapter(it, chapter)?.read != true }) return
        val keys = ChapterKeyBusinessService.keys(entry.chapters)
        // A chapter still downloading, in any version of its key, keeps its files.
        val key = keys.keyOf(chapter)
        val versions =
            key?.let { keys.versions(it).map { version -> ReadingProgressBusinessService.identity(version.chapter) } }.orEmpty().toSet() +
                chapter
        if (queue.unfinished().any { ChapterIdentity(it.sourceId, it.mangaId, it.chapterId) in versions }) return
        val binding = entry.binding
        val downloaded =
            DownloadedChapterBusinessService.of(
                downloads.ofWork(entry.libraryId, binding?.sourceId, binding?.mangaId),
                keys,
                chapter,
                entry.libraryId,
            ) ?: return
        runCatching { remove(downloaded) }
    }

    private fun entry(chapter: ChapterIdentity): LibraryEntry? =
        library.entry(MangaIdentity(chapter.sourceId, chapter.mangaId)) ?: library.resolve(chapter.sourceId, chapter.mangaId)
}
