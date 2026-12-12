package app.mangahappiness.application.services

import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.LibraryAutomationStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.library.AutomaticDownloadSettings
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.library.ChapterDiscovery
import app.mangahappiness.domain.models.library.DiscoveryOutcome
import app.mangahappiness.domain.models.library.LibraryAdmission

/**
 * Admits discovered chapters to the download queue. Discoveries of a chapter check are handled
 * when the check of their source finishes; other discoveries (a curator opening a stale work) on
 * the next [tick]. Each discovery is handled once and every chapter records its outcome.
 */
class AutomaticDownloadService(
    private val store: LibraryAutomationStore,
    private val sources: SourceService,
    private val jobs: DownloadService,
    private val queue: QueueStore,
    private val downloads: DownloadedChapterStore,
    private val categories: CategoryStore,
) {
    fun settings(): AutomaticDownloadSettings = store.downloadSettings()

    fun saveSettings(value: AutomaticDownloadSettings): AutomaticDownloadSettings = store.saveDownloadSettings(value)

    /** Handles the given discoveries, unless already handled. */
    @Synchronized
    fun admit(discoveries: List<ChapterDiscovery>) {
        val ids = discoveries.mapTo(mutableSetOf()) { it.id }
        store.pendingDiscoveries().filter { it.id in ids }.forEach(::handle)
    }

    /** Handles pending discoveries outside a running chapter check ([runningRunId]). */
    @Synchronized
    fun tick(runningRunId: String?) {
        store.pendingDiscoveries().filter { it.runId == null || it.runId != runningRunId }.forEach(::handle)
    }

    private fun handle(discovery: ChapterDiscovery) {
        val ids = discovery.chapters.map { it.reference.id }

        fun all(outcome: DiscoveryOutcome) = store.handled(discovery.id, ids.associateWith { outcome to null })

        if (!store.downloadSettings().downloadNew) return all(DiscoveryOutcome.SKIPPED_DISABLED)
        val entry = sources.libraryMembershipById(discovery.libraryId) ?: return all(DiscoveryOutcome.SKIPPED_SOURCE)
        if (!categories.rule(CategoryUse.DOWNLOAD.key).admits(categories.categoriesOf(entry.libraryId))) {
            return all(DiscoveryOutcome.SKIPPED_CATEGORY)
        }
        val binding = entry.binding ?: return all(DiscoveryOutcome.SKIPPED_SOURCE)
        if (!sources.readable(binding.sourceId)) return all(DiscoveryOutcome.SKIPPED_SOURCE)

        val skipDuplicates = store.downloadSettings().skipDuplicates
        // A number is taken by an unfinished job or a downloaded chapter of the work (linked to it, or of
        // its upstream work); any version of a chapter counts.
        val taken =
            queue
                .unfinished()
                .filter { it.libraryId == entry.libraryId || (it.sourceId == binding.sourceId && it.mangaId == binding.mangaId) }
                .mapNotNullTo(mutableSetOf()) { it.chapterNumber }
        downloads.ofWork(entry.libraryId, binding.sourceId, binding.mangaId).mapNotNullTo(taken) { it.chapterNumber }
        val outcomes = linkedMapOf<String, Pair<DiscoveryOutcome, String?>>()
        val admitted = mutableListOf<String>()
        for (chapter in discovery.chapters) {
            val number = chapter.canonicalNumber?.text
            if (skipDuplicates && number != null && number in taken) {
                outcomes[chapter.reference.id] = DiscoveryOutcome.SKIPPED_DUPLICATE to null
            } else {
                admitted += chapter.reference.id
                number?.let(taken::add)
            }
        }
        if (admitted.isNotEmpty()) {
            try {
                val selection = sources.librarySelection(entry.libraryId, entry.bindingRevision, admitted)
                val admittedJobs =
                    jobs.submit(
                        selection.manga,
                        selection.chapters,
                        selection.sourceRevision,
                        LibraryAdmission(entry.libraryId, entry.bindingRevision),
                        JobOrigin.AUTOMATIC,
                        discovery.id,
                    )
                val byChapter = admittedJobs.associateBy { it.chapterId }
                for (id in admitted) {
                    outcomes[id] = byChapter[id]?.let { DiscoveryOutcome.ADMITTED to it.id } ?: (DiscoveryOutcome.FAILED to null)
                }
            } catch (_: RuntimeException) {
                admitted.forEach { outcomes[it] = DiscoveryOutcome.FAILED to null }
            }
        }
        store.handled(discovery.id, outcomes)
    }
}
