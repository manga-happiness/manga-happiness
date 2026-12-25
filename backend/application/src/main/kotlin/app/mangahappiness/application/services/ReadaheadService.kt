package app.mangahappiness.application.services

import app.mangahappiness.application.models.ReadaheadWatch
import app.mangahappiness.application.models.ReaderOrigin
import app.mangahappiness.application.models.Reading
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.LibraryAutomationStore
import app.mangahappiness.application.stores.ReadaheadWatchStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.library.LibraryAdmission
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.library.ReadaheadSettings
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.services.ChapterVariantBusinessService
import app.mangahappiness.domain.services.ReadaheadBusinessService
import app.mangahappiness.domain.services.ReadingProgressBusinessService

class ReadaheadService(
    private val watches: ReadaheadWatchStore,
    private val automation: LibraryAutomationStore,
    private val categories: CategoryStore,
    private val sources: SourceService,
    private val progress: ReadingProgressStore,
    private val downloads: DownloadedChapterStore,
    private val jobs: DownloadService,
    /** Runs work that waits for the source away from the reader's request, which it must never delay. */
    private val later: (() -> Unit) -> Unit,
) {
    fun settings(): ReadaheadSettings = automation.readaheadSettings()

    fun saveSettings(value: ReadaheadSettings): ReadaheadSettings = automation.saveReadaheadSettings(value)

    fun recordOpening(
        reading: Reading,
        ttlMillis: Long,
    ) {
        val chapter = ChapterIdentity(reading.sourceId, reading.mangaId, reading.chapterId)
        val wasRead = progress.chapter(reading.userId, chapter)?.read == true
        watches.open(
            reading.userId,
            chapter,
            ReadaheadWatch(reading.imageCount, reading.origin, wasRead),
            ttlMillis,
        )
    }

    /**
     * The OPDS stream served image [imageIndex] of [chapter], of [imageCount]: the first request
     * without an open watch opens one (a downloaded reading lasting [ttlMillis], read or not as the
     * progress says now), then the image counts as the position reached.
     */
    fun onStreamPage(
        userId: String,
        role: UserRole,
        chapter: ChapterIdentity,
        imageCount: Int,
        imageIndex: Int,
        ttlMillis: Long,
    ) {
        if (!role.includes(UserRole.CURATOR)) return
        if (watches.watch(userId, chapter) == null) {
            val wasRead = progress.chapter(userId, chapter)?.read == true
            watches.open(userId, chapter, ReadaheadWatch(imageCount, ReaderOrigin.DOWNLOADED, wasRead), ttlMillis)
        }
        onPosition(userId, role, chapter, imageIndex)
    }

    fun onPosition(
        userId: String,
        role: UserRole,
        chapter: ChapterIdentity,
        imageIndex: Int,
    ) {
        if (!role.includes(UserRole.CURATOR)) return
        val watch = watches.watch(userId, chapter) ?: return
        if (watch.wasRead || watch.fired) return
        if ((imageIndex + 1L) * 4 < watch.imageCount) return

        val settings = settings()
        if (settings.count == 0) return
        if (watch.origin == ReaderOrigin.ONLINE && !settings.includeOnline) return
        val entry = sources.libraryMembership(chapter.sourceId, chapter.mangaId) ?: return
        val binding = entry.binding ?: return
        if (!sources.readable(binding.sourceId)) return
        if (!categories.rule(CategoryUse.READAHEAD.key).admits(categories.categoriesOf(entry.libraryId))) return
        if (!watches.claim(userId, chapter, watch)) return
        if (sources.outdated(entry)) {
            later { admitNext(userId, chapter, sources.renewed(entry), settings) }
        } else {
            admitNext(userId, chapter, entry, settings)
        }
    }

    private fun admitNext(
        userId: String,
        chapter: ChapterIdentity,
        entry: LibraryEntry,
        settings: ReadaheadSettings,
    ) {
        val binding = entry.binding ?: return
        val groups = ChapterVariantBusinessService.groups(entry, downloads.ofWork(entry.libraryId, binding.sourceId, binding.mangaId))
        val chapters = ChapterVariantBusinessService.collapsed(groups, chapter.chapterId)
        if (chapters.none { ReadingProgressBusinessService.identity(it) == chapter }) return
        val read =
            if (settings.skipRead) {
                val readIdentities =
                    progress.work(userId, binding.sourceId, binding.mangaId).filter { it.read }.mapTo(hashSetOf()) { it.chapter }
                groups
                    .filter { group -> group.variants.any { ReadingProgressBusinessService.identity(it) in readIdentities } }
                    .mapTo(hashSetOf()) { it.shown.reference.id }
            } else {
                emptySet()
            }
        val unavailable = entry.chapters.filterNot { it.availableAtSource }.mapTo(hashSetOf()) { it.id }
        val candidates = ReadaheadBusinessService.candidates(chapters, chapter.chapterId, settings.count, read, unavailable)
        if (candidates.isEmpty()) return
        val selection = sources.librarySelection(entry.libraryId, entry.bindingRevision, candidates.map { it.reference.id })
        jobs.submitReadahead(
            selection.manga,
            selection.chapters,
            selection.sourceRevision,
            LibraryAdmission(entry.libraryId, entry.bindingRevision),
        )
    }
}
