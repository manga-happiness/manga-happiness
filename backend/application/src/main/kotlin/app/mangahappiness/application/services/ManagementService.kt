package app.mangahappiness.application.services

import app.mangahappiness.application.QueueFailure
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.models.ChapterCheckWork
import app.mangahappiness.application.models.ChapterView
import app.mangahappiness.application.models.CoverContent
import app.mangahappiness.application.models.DetailsView
import app.mangahappiness.application.models.DownloadedChapterView
import app.mangahappiness.application.models.InterventionView
import app.mangahappiness.application.models.JobHistoryView
import app.mangahappiness.application.models.JobView
import app.mangahappiness.application.models.LibraryCandidate
import app.mangahappiness.application.models.LibraryPage
import app.mangahappiness.application.models.ManagementSnapshot
import app.mangahappiness.application.models.MangaView
import app.mangahappiness.application.models.ReplacedChapterView
import app.mangahappiness.application.models.SearchView
import app.mangahappiness.application.models.SessionView
import app.mangahappiness.application.models.StatusFilter
import app.mangahappiness.application.models.StoredCover
import app.mangahappiness.application.models.WorkEditingView
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.domain.models.catalog.CatalogPart
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.download.QueueSnapshot
import app.mangahappiness.domain.models.library.ChapterCheckItem
import app.mangahappiness.domain.models.library.ChapterVariants
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.domain.services.ChapterKeyBusinessService
import app.mangahappiness.domain.services.ChapterVariantBusinessService
import app.mangahappiness.domain.services.DownloadAdmissionBusinessService
import app.mangahappiness.domain.services.DownloadRetryBusinessService
import app.mangahappiness.domain.services.DownloadedChapterBusinessService
import app.mangahappiness.domain.services.ReaderChapterOrderBusinessService
import app.mangahappiness.domain.services.WorkNsfwBusinessService
import app.mangahappiness.domain.services.WorkTitleBusinessService
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Explicit public projections prevent wire/acquisition data from reaching browsers or SSE. */
class ManagementService(
    private val settings: SettingsStore,
    private val queue: QueueStore,
    private val sources: SourceService,
    private val downloads: DownloadService,
    private val downloaded: DownloadedChapterStore,
    private val covers: LibraryCoverService? = null,
    private val categories: CategoryStore? = null,
    private val progress: ReadingProgressService? = null,
    private val orderUnfinished: (QueueSnapshot) -> List<DownloadJob> = {
        DownloadAdmissionBusinessService.presentationOrder(it, settings.settings(), emptySet(), null, System.currentTimeMillis())
    },
    private val changeAllDownloads: (String) -> Int = downloads::changeAll,
    /** Links of chapter thumbnails in a work's chapter list. */
    private val thumbnails: ChapterThumbnailService? = null,
) {
    fun settings(): DownloadSettings = settings.settings()

    fun saveSettings(value: DownloadSettings): DownloadSettings = value.also(settings::saveSettings)

    fun search(
        sourceId: String,
        page: Int,
        query: String,
        filters: Map<String, Any?>,
        forceRefresh: Boolean = false,
        requestId: String? = null,
    ): SearchView =
        sources.search(sourceId, page, query, filters, forceRefresh, requestId).let {
            SearchView(
                it.items.map { item ->
                    manga(item)
                },
                it.page,
                it.hasNextPage,
            )
        }

    fun details(
        sourceId: String,
        mangaId: String,
        forceRefresh: Boolean = false,
        part: CatalogPart = CatalogPart.ALL,
    ): DetailsView = details(sources.details(sourceId, mangaId, forceRefresh, part))

    fun library(): List<MangaView> {
        val stored = covers?.stored().orEmpty()
        val memberships = categories?.memberships().orEmpty()
        return sources.library().map { libraryManga(it, stored[it.libraryId], memberships[it.libraryId]) }
    }

    fun libraryPage(
        query: String,
        categoryIds: Set<String>,
        page: Int,
        size: Int,
        status: StatusFilter? = null,
        hideNsfw: Boolean = false,
    ): LibraryPage<MangaView> {
        val memberships = categories?.memberships().orEmpty()
        val (candidates, hasMore, libraryEmpty, total) =
            selectLibraryPage(sources.libraryCandidates(), query, page, size, { matchingLibraryIds(it, status) }, hideNsfw) {
                matchesLibraryCategory(memberships[it.libraryId].orEmpty(), categoryIds)
            }
        val ids = candidates.map(LibraryCandidate::libraryId)
        val entries = sources.libraryEntries(ids)
        val stored = covers?.stored(entries.keys).orEmpty()
        val items = ids.mapNotNull { id -> entries[id]?.let { libraryManga(it, stored[id], memberships[id]) } }
        return LibraryPage(items, hasMore, libraryEmpty, total)
    }

    internal fun matchingLibraryIds(
        ids: List<String>,
        status: StatusFilter?,
    ): Set<String> =
        if (status == null || status.selected.isEmpty()) ids.toSet() else checkNotNull(progress).matchingLibraryIds(ids, status)

    fun libraryEntryById(id: String): DetailsView = libraryView(sources.libraryEntryById(id))

    fun resolveLibrary(
        source: String,
        id: String,
    ): DetailsView {
        val entry = sources.resolveLibrary(source, id)
        return libraryView(entry).copy(chaptersNeedRefresh = sources.chapterRefreshPart(entry) != null)
    }

    fun refreshLibraryEntry(
        id: String,
        expectedRevision: Long,
        part: CatalogPart,
        ifChaptersStale: Boolean = false,
    ): DetailsView = libraryView(sources.refreshLibraryEntry(id, expectedRevision, part, ifChaptersStale))

    /** The works of a chapter check report with what their rows show while they are still in the library. */
    fun checkWorks(items: List<ChapterCheckItem>): List<ChapterCheckWork> {
        val entries = sources.libraryEntries(items.map { it.libraryId }.distinct())
        val stored = covers?.stored(entries.keys).orEmpty()
        return items.map { item ->
            val entry = entries[item.libraryId] ?: return@map ChapterCheckWork(item)
            ChapterCheckWork(
                item,
                inLibrary = true,
                coverUrl = libraryCoverUrl(entry, stored[entry.libraryId]),
                url = safeLink(entry.snapshot.details.manga.reference.url),
                librarySourceId = entry.canonicalSourceId,
            )
        }
    }

    /** Library cover address: versioned by content once stored, so a replaced cover never reuses a cached image. */
    fun libraryCoverUrl(
        entry: LibraryEntry,
        stored: StoredCover? = covers?.stored(entry.libraryId),
    ): String? =
        libraryCoverUrl(
            entry.libraryId,
            entry.binding != null &&
                !entry.snapshot.details.manga.coverUrl
                    .isNullOrBlank(),
            stored,
        )

    internal fun libraryCoverUrl(
        libraryId: String,
        hasSourceCover: Boolean,
        stored: StoredCover?,
    ): String? {
        val base = "/api/library/entries/${segment(libraryId)}/cover"
        return when {
            stored != null -> "$base?v=${stored.version}"
            hasSourceCover -> base
            else -> null
        }
    }

    /** Obtains the cover again even with a stored copy; a failure keeps the copy and is reported. */
    fun refreshLibraryCover(id: String): String {
        val service = covers ?: throw SourceFailure("COVER_NOT_FOUND")
        val stored = service.refresh(id)
        return requireNotNull(libraryCoverUrl(sources.libraryEntryById(id), stored))
    }

    /** The address of [stored], the cover a person just gave the work [id]. */
    fun storedCoverUrl(
        id: String,
        stored: StoredCover,
    ): String = requireNotNull(libraryCoverUrl(id, hasSourceCover = false, stored))

    fun libraryCover(id: String): CoverContent = covers?.serve(id) ?: sourceCover(sources.libraryEntryById(id))

    /** A cover not stored yet, read from the bound source. */
    private fun sourceCover(entry: LibraryEntry): CoverContent {
        if (entry.binding == null) throw SourceFailure("COVER_NOT_FOUND")
        return content(sources.cover(entry.snapshot.details.manga))
    }

    private fun content(value: Pair<String, ByteArray>) =
        CoverContent(value.first, value.second.size.toLong(), null) { ByteArrayInputStream(value.second) }

    private fun libraryManga(
        entry: LibraryEntry,
        stored: StoredCover? = covers?.stored(entry.libraryId),
        categoryIds: Set<String>? = categories?.categoriesOf(entry.libraryId),
    ): MangaView =
        manga(entry.snapshot.details.manga, "library").copy(
            sourceId = entry.canonicalSourceId,
            inLibrary = true,
            libraryId = entry.libraryId,
            librarySourceId = entry.canonicalSourceId,
            bindingRevision = entry.bindingRevision,
            coverUrl = libraryCoverUrl(entry, stored),
            categories = categoryIds.orEmpty().sorted(),
            nsfw = WorkNsfwBusinessService.effective(entry),
            nsfwClassification = entry.nsfw.name,
        )

    private fun libraryView(entry: LibraryEntry): DetailsView {
        val cover = covers?.stored(entry.libraryId)
        return details(
            entry.snapshot,
            "library",
            entry,
        ).copy(
            manga = libraryManga(entry, cover),
            obtainedAt = entry.snapshot.obtainedAt,
            addedAt = entry.addedAt,
            alternativeTitles = entry.metadata.alternativeTitles,
            editing = WorkEditingView(entry.metadata, cover != null, cover?.chosen == true),
        )
    }

    fun libraryEntry(
        sourceId: String,
        mangaId: String,
    ): DetailsView {
        val entry = sources.libraryEntry(sourceId, mangaId)
        return libraryView(entry)
    }

    fun addToLibrary(
        sourceId: String,
        mangaId: String,
    ): DetailsView {
        sources.addToLibrary(sourceId, mangaId)
        return libraryEntry(sourceId, mangaId)
    }

    fun removeFromLibrary(
        sourceId: String,
        mangaId: String,
    ) = sources.removeFromLibrary(sourceId, mangaId)

    fun libraryDetails(
        sourceId: String,
        mangaId: String,
        forceRefresh: Boolean,
        part: CatalogPart = CatalogPart.ALL,
    ): DetailsView {
        sources.libraryDetails(sourceId, mangaId, forceRefresh, part)
        return libraryEntry(sourceId, mangaId)
    }

    /** Jobs of a saved work share its stored library cover; other jobs still obtain theirs from the source. */
    fun jobCover(id: String): CoverContent {
        val job = downloads.job(id)
        val saved = job.libraryId?.let(sources::libraryMembershipById)
        if (saved != null && covers != null) return covers.serve(saved.libraryId)
        return content(sources.cover(job.mangaSnapshot ?: throw SourceFailure("COVER_NOT_FOUND")))
    }

    fun submit(
        sourceId: String,
        mangaId: String,
        chapterIds: List<String>,
        libraryId: String? = null,
        expectedBindingRevision: Long? = null,
    ): List<JobView> {
        if (libraryId == null) {
            require(expectedBindingRevision == null)
            return jobs(downloads.submit(sourceId, mangaId, chapterIds))
        }
        val entry = sources.libraryEntryById(libraryId)
        if (entry.binding?.sourceId != sourceId || entry.binding?.mangaId != mangaId) throw QueueFailure("STALE_LIBRARY_BINDING")
        return jobs(downloads.submitLibrary(libraryId, requireNotNull(expectedBindingRevision), chapterIds))
    }

    fun job(id: String): JobView = job(downloads.job(id))

    fun action(
        id: String,
        action: String,
    ): JobView =
        job(
            when (action) {
                "pause" -> downloads.pause(id)
                "resume" -> downloads.resume(id)
                "cancel" -> downloads.cancel(id)
                "retry" -> downloads.retry(id)
                "redo" -> downloads.redo(id)
                else -> throw QueueFailure("UNKNOWN_ACTION")
            },
        )

    /** Deletes finished job [id] from the history; its downloaded chapter stays. */
    fun deleteJob(id: String) = downloads.delete(id)

    /** Deletes every finished job from the history; returns how many. */
    fun clearHistory(): Int = downloads.clearHistory()

    fun bulkAction(action: String): Int = changeAllDownloads(action)

    /**
     * One page of the queue and history; each completed job says whether its downloaded chapter still exists.
     */
    fun history(
        page: Int,
        size: Int,
        origin: JobOrigin?,
        status: StatusFilter? = null,
        hideNsfw: Boolean = false,
    ): JobHistoryView {
        if (page !in 1..MAX_HISTORY_PAGE || size !in 1..MAX_HISTORY_SIZE) throw QueueFailure("INVALID_PAGE")
        val byStatus = status != null && status.selected.isNotEmpty()
        val filter: ((List<DownloadJob>) -> List<DownloadJob>)? =
            if (byStatus || hideNsfw) {
                { jobs -> filterHistory(jobs, status?.takeIf { byStatus }, hideNsfw) }
            } else {
                null
            }
        val history = queue.history(page, size, origin, orderUnfinished, filter)
        val lookups = JobLookups(history.jobs, covers?.stored().orEmpty())
        val kept = downloaded.present(history.jobs.map { it.id })
        return JobHistoryView(
            history.jobs.map { job ->
                job(
                    job,
                    // Finished jobs keep their pages too, so the history shows how many were downloaded.
                    queue.pages(job.id).count { it.status == PageStatus.COMPLETE },
                    lookups,
                    if (job.id in kept) downloaded.downloaded(job.id) else null,
                )
            },
            history.total,
            history.unfinished,
            history.completed,
            history.waiting,
            history.finished,
        )
    }

    private fun filterHistory(
        jobs: List<DownloadJob>,
        status: StatusFilter?,
        hideNsfw: Boolean,
    ): List<DownloadJob> {
        val nsfw = if (hideNsfw) jobNsfw(jobs) else emptyMap()
        val eligible = jobs.filter { nsfw[it.id] != true }
        if (status == null) return eligible
        val statuses = checkNotNull(progress).jobStatuses(status.userId, eligible)
        return eligible.zip(statuses).filter { (_, values) -> status.matches(values) }.map { it.first }
    }

    /**
     * The downloaded chapters of the work [sourceId]/[mangaId] (a library work by any of its
     * identities), each with the listed chapter it is read for. Local data only; no source query.
     */
    fun downloadedChapters(
        sourceId: String,
        mangaId: String,
        libraryOnly: Boolean,
    ): List<DownloadedChapterView> {
        val entry = sources.libraryMembership(sourceId, mangaId) ?: runCatching { sources.resolveLibrary(sourceId, mangaId) }.getOrNull()
        if (libraryOnly && entry == null) return emptyList()
        val binding = entry?.binding
        val work = downloaded.ofWork(entry?.libraryId, binding?.sourceId ?: sourceId, binding?.mangaId ?: mangaId)
        val keys = ChapterKeyBusinessService.keys(entry?.chapters)
        val locals =
            entry
                ?.chapters
                .orEmpty()
                .filter { it.local }
                .mapTo(mutableSetOf()) { it.id }
        return work.map { chapter ->
            val listed = chapter.chapterKey?.let(keys::current)?.chapter
            val listedIdentity = listed?.let(::identity) ?: chapter.identity
            DownloadedChapterView(
                chapter.id,
                chapter.chapterId,
                chapter.chapterKey,
                listedIdentity.chapterId,
                // The download of a local chapter the source now lists is that chapter's own.
                DownloadedChapterBusinessService.previousVersion(chapter, listedIdentity) && chapter.chapterId !in locals,
            )
        }
    }

    /** The public queue: only unfinished jobs, in the same order as the history listing. */
    fun snapshot(): ManagementSnapshot {
        val snapshot = queue.snapshot()
        val jobs = orderUnfinished(snapshot)
        val lookups = JobLookups(jobs, covers?.stored().orEmpty())
        return ManagementSnapshot(
            snapshot.cursor,
            jobs.map { job(it, snapshot.pages[it.id].orEmpty().count { page -> page.status == PageStatus.COMPLETE }, lookups) },
            queue.sessions().map(::SessionView),
            queue.interventions(includeDismissed = false).map(::intervention),
        )
    }

    fun clearInterventionHistory() {
        queue.dismissFinishedInterventions()
    }

    fun refreshRuntime(): ManagementSnapshot {
        sources.refreshState()
        return snapshot()
    }

    fun cursor(): Long = queue.cursor()

    fun downloadedCursor(): Long = queue.downloadedCursor()

    /** Whether the work of each job is NSFW: its library work's effective value, otherwise its installed source's. */
    private fun jobNsfw(jobs: List<DownloadJob>): Map<String, Boolean> {
        val lookups = JobLookups(jobs)
        return jobs.associate { job -> job.id to lookups.nsfw(job) }
    }

    private fun job(value: DownloadJob): JobView = jobs(listOf(value)).single()

    private fun jobs(values: List<DownloadJob>): List<JobView> {
        val lookups = JobLookups(values)
        return values.map { value ->
            job(
                value,
                queue.pages(value.id).count { it.status == PageStatus.COMPLETE },
                lookups,
                if (value.status in COMPLETED) downloaded.downloaded(value.id) else null,
            )
        }
    }

    private fun job(
        value: DownloadJob,
        completedPages: Int,
        lookups: JobLookups,
        downloaded: DownloadedChapter? = null,
    ): JobView {
        val manga = value.mangaSnapshot
        val saved = lookups.work(value)
        val removed = value.status in COMPLETED && downloaded == null
        return JobView(
            value.id,
            value.sourceId,
            value.mangaId,
            value.chapterId,
            value.mangaTitle,
            value.chapterName,
            value.status.name,
            completedPages,
            value.sourcePageCount,
            downloaded?.fileCount ?: if (removed) 0 else value.outputFileCount,
            value.errorCode,
            value.warning,
            value.interventionId,
            downloaded?.relativePath,
            value.options.saveAsCbz,
            value.options.splitTallImages,
            value.options.splitTargetHeightPx,
            value.revision,
            value.createdAt,
            value.updatedAt,
            mangaUrl = safeLink(manga?.reference?.url),
            chapterUrl = safeLink(value.chapterReference.url),
            coverUrl = jobCoverUrl(value, saved, lookups.covers),
            inLibrary = saved != null,
            libraryId = saved?.libraryId,
            librarySourceId = saved?.canonicalSourceId,
            outputRemoved = removed,
            origin = value.origin.name,
            nsfw = lookups.nsfw(value),
            waitsUntil = DownloadRetryBusinessService.siteWait(value),
        )
    }

    /**
     * What the job views of one listing share, read once for all its jobs instead of once per job:
     * their library works, the `nsfw` of their sources and, for a listing, the stored covers.
     */
    private inner class JobLookups(
        jobs: List<DownloadJob>,
        val covers: Map<String, StoredCover>? = null,
    ) {
        private val works = sources.libraryEntries(jobs.mapNotNull { it.libraryId }.toSet())
        private val installed = mutableMapOf<String, Boolean?>()

        fun work(job: DownloadJob): LibraryEntry? = job.libraryId?.let(works::get)

        fun nsfw(job: DownloadJob): Boolean =
            work(job)?.let(WorkNsfwBusinessService::effective)
                ?: (installed.computeIfAbsent(job.sourceId) { sources.sourceNsfw(it) } == true)
    }

    private fun jobCoverUrl(
        value: DownloadJob,
        saved: LibraryEntry?,
        known: Map<String, StoredCover>?,
    ): String? {
        val base = "/api/downloads/${segment(value.id)}/cover"
        val stored = saved?.let { known?.get(it.libraryId) ?: if (known == null) covers?.stored(it.libraryId) else null }
        return when {
            stored != null -> "$base?v=${stored.version}"
            saved != null && saved.binding == null -> null
            value.mangaSnapshot?.coverUrl.isNullOrBlank() -> null
            else -> base
        }
    }

    private fun manga(
        value: Manga,
        scope: String = "catalog",
    ): MangaView {
        val saved = sources.libraryMembership(value.reference.sourceId, value.reference.id)
        val identity = MangaIdentity(value.reference.sourceId, value.reference.id)
        // A result of a library work, under any identity it was ever bound to, takes the work's value.
        val work = saved ?: sources.libraryEntriesByWork(setOf(identity))[identity]
        return MangaView(
            value.reference.sourceId,
            value.reference.id,
            value.title,
            coverUrl(value, scope),
            value.description,
            value.genres,
            safeLink(value.reference.url),
            saved != null,
            libraryId = saved?.libraryId,
            librarySourceId = saved?.canonicalSourceId,
            bindingRevision = saved?.bindingRevision,
            nsfw = work?.let(WorkNsfwBusinessService::effective) ?: (sources.sourceNsfw(value.reference.sourceId) == true),
        )
    }

    private fun details(
        snapshot: CatalogSnapshot,
        scope: String = "catalog",
        entry: LibraryEntry? = null,
    ): DetailsView {
        val manga = snapshot.details.manga.reference
        val binding = entry?.binding
        val work = downloaded.ofWork(entry?.libraryId, binding?.sourceId ?: manga.sourceId, binding?.mangaId ?: manga.id)
        val downloadedIdentities = work.mapTo(mutableSetOf()) { it.identity }
        // The downloaded chapter of a library chapter is the one of its chapter key, previous versions included.
        val keys = ChapterKeyBusinessService.keys(entry?.chapters)
        val read = { chapter: Chapter -> DownloadedChapterBusinessService.of(work, keys, identity(chapter), entry?.libraryId) }
        // A local chapter the source now lists was merged into it: it is no previous version to show.
        val locals =
            entry
                ?.chapters
                .orEmpty()
                .filter { it.local }
                .mapTo(mutableSetOf()) { it.id }
        val replaced =
            entry
                ?.chapters
                .orEmpty()
                .filter { it.superseded && !it.local }
                .groupBy { checkNotNull(it.supersededBy) }
        // A library work shows the variants of one chapter number as one chapter.
        val groups =
            if (entry == null) {
                snapshot.details.chapters.map { ChapterVariants(it, it, listOf(it)) }
            } else {
                ChapterVariantBusinessService.groups(
                    snapshot.details.chapters,
                    available = { entry.chapter(it.reference.id)?.availableAtSource != false },
                    downloadedAt = { read(it)?.createdAt },
                )
            }
        val chapters = ChapterVariantBusinessService.collapsed(groups)
        val thumbnailLinks = entry?.let { thumbnails?.libraryLinks(it) }.orEmpty()
        val thumbnail = { chapter: Chapter ->
            if (entry != null) {
                thumbnailLinks[chapter.reference.id]
            } else {
                thumbnails?.catalogLink(chapter.reference.sourceId, chapter.mangaId, chapter.reference.id, chapter.thumbnailUrl)
            }
        }
        val readingOrder =
            ReaderChapterOrderBusinessService
                .ordered(chapters)
                .mapIndexed { index, chapter -> chapter.reference.id to index }
                .toMap()
        return DetailsView(
            manga(snapshot.details.manga, scope),
            groups.map { group ->
                val it = group.shown
                val download = read(it)
                // Files of a previous version, or of a variant that is not the latest one.
                val previous =
                    download != null &&
                        (
                            group.latest.reference.id != it.reference.id ||
                                (DownloadedChapterBusinessService.previousVersion(download, identity(it)) && download.chapterId !in locals)
                        )
                ChapterView(
                    it.reference.id,
                    it.name,
                    it.number,
                    it.uploadedAt,
                    safeLink(it.reference.url),
                    readingOrder.getValue(it.reference.id),
                    it.reference.sourceId,
                    it.mangaId,
                    download != null,
                    entry?.chapter(it.reference.id)?.availableAtSource ?: true,
                    replaced[it.reference.id].orEmpty().map { old ->
                        ReplacedChapterView(
                            old.id,
                            old.chapter.name,
                            old.chapter.number,
                            old.chapter.reference.sourceId,
                            old.chapter.mangaId,
                            ChapterIdentity(old.chapter.reference.sourceId, old.chapter.mangaId, old.id) in downloadedIdentities,
                            old.availableAtSource && !old.superseded,
                        )
                    },
                    previous,
                    if (entry == null) null else group.latest.reference.id,
                    group.others.map { other ->
                        ReplacedChapterView(
                            other.reference.id,
                            other.name,
                            other.number,
                            other.reference.sourceId,
                            other.mangaId,
                            read(other) != null,
                            entry?.chapter(other.reference.id)?.availableAtSource != false,
                        )
                    },
                    download?.id,
                    it.reference.id in locals,
                    thumbnail(it),
                )
            },
            chaptersObtainedAt = snapshot.chaptersObtainedAt,
            alternativeTitles =
                snapshot.details.manga.let { manga ->
                    val shown = foldedLibraryTitle(manga.title)
                    WorkTitleBusinessService.informed(manga.alternateTitles).filter { foldedLibraryTitle(it) != shown }
                },
        )
    }

    private fun segment(text: String) = URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20")

    private fun coverUrl(
        value: Manga?,
        scope: String,
    ): String? {
        if (value?.coverUrl.isNullOrBlank()) return null

        return "/api/$scope/${segment(value.reference.sourceId)}/${segment(value.reference.id)}/cover"
    }

    private fun intervention(value: Intervention): InterventionView =
        InterventionView(
            value.id,
            value.sourceId,
            value.sessionId,
            value.state,
            value.reason,
            value.revision,
            value.updatedAt,
            value.browserAvailable,
            value.endReason,
        )
}

internal fun safeLink(value: String?): String? =
    runCatching {
        val uri = URI(value ?: return null)
        if (uri.scheme in setOf("https", "http") && uri.host != null && uri.userInfo == null) uri.toASCIIString() else null
    }.getOrNull()

private fun identity(chapter: Chapter) = ChapterIdentity(chapter.reference.sourceId, chapter.mangaId, chapter.reference.id)

private val COMPLETED = setOf(JobStatus.COMPLETED, JobStatus.COMPLETED_WITH_WARNING)

private const val MAX_HISTORY_PAGE = 100_000
private const val MAX_HISTORY_SIZE = 100
