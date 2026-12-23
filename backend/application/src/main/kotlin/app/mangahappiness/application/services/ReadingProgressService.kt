package app.mangahappiness.application.services

import app.mangahappiness.application.models.HistoryRecord
import app.mangahappiness.application.models.OpdsCompletion
import app.mangahappiness.application.models.ProgressSave
import app.mangahappiness.application.models.StatusFilter
import app.mangahappiness.application.models.StatusLookup
import app.mangahappiness.application.models.WorkChapterStatuses
import app.mangahappiness.application.models.WorkProgress
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.ChapterStatus
import app.mangahappiness.domain.models.progress.LibraryReading
import app.mangahappiness.domain.models.progress.NextReading
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.ReadingProgressRuleViolation
import app.mangahappiness.domain.services.ChapterKeyBusinessService
import app.mangahappiness.domain.services.ChapterStatusBusinessService
import app.mangahappiness.domain.services.ChapterVariantBusinessService
import app.mangahappiness.domain.services.DownloadedChapterBusinessService
import app.mangahappiness.domain.services.ReaderChapterOrderBusinessService
import app.mangahappiness.domain.services.ReadingProgressBusinessService

/**
 * The signed-in user's reading progress. Every operation is owned by the authenticated user and
 * addresses a chapter by its identity (the store gives a library chapter the read state of its
 * chapter key); the chapter list, when needed, is the reader's: the catalog
 * kept in memory, else the library's stored list, detached works included. [completed] runs after
 * a completion was committed and [marked] after a manual mark, so tracker sends never hold a SQLite
 * transaction; [completedFromOpds] runs instead after a completion through OPDS, with what the key
 * lets it trigger.
 */
class ReadingProgressService(
    private val store: ReadingProgressStore,
    private val library: LibraryRepository,
    private val sources: SourceService,
    private val downloads: DownloadedChapterStore,
    private val completed: (String, ChapterIdentity) -> Unit = { _, _ -> },
    private val marked: (String, ChapterIdentity, Boolean) -> Unit = { _, _, _ -> },
    /** Chapters a manual action just marked read, for the automatic removal. */
    private val markedRead: (String, List<ChapterIdentity>) -> Unit = { _, _ -> },
    private val statusChanged: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val historyChanged: (String) -> Unit = {},
    private val completedFromOpds: (String, ChapterIdentity, OpdsCompletion) -> Unit = { _, _, _ -> },
) {
    fun work(
        userId: String,
        sourceId: String,
        mangaId: String,
        libraryOnly: Boolean = false,
    ): WorkProgress {
        val work = MangaIdentity(sourceId.validId(), mangaId.validId())
        val entry = library.entry(work) ?: library.resolve(work.sourceId, work.mangaId)
        if (libraryOnly && entry == null) return WorkProgress(emptyList(), NextReading.Unavailable)
        val chapters =
            entry?.snapshot?.details?.chapters ?: sources
                .cachedDetails(work.sourceId, work.mangaId)
                ?.details
                ?.chapters
                .orEmpty()
        val listed = chapters.map(ReadingProgressBusinessService::identity).toSet()
        val (ordered, saved) =
            grouped(entry, chapters, store.work(userId, work.sourceId, work.mangaId).associateBy { it.chapter }, downloads.all())
        val next = ReadingProgressBusinessService.next(ordered, saved, readable(unavailable(listOfNotNull(entry)), listOfNotNull(entry)))
        return WorkProgress(saved.values.filter { it.chapter in listed }, next)
    }

    /** Reading summaries of the signed-in user, resolved together from the saved library. */
    fun libraryReading(userId: String): Map<String, LibraryReading> {
        val entries = library.library()
        if (entries.isEmpty()) return emptyMap()
        val identities = entries.mapTo(mutableSetOf(), LibraryEntry::identity)
        val saved = store.works(userId, identities).groupBy { MangaIdentity(it.chapter.sourceId, it.chapter.mangaId) }
        val canRead = readable(unavailable(entries), entries)
        val downloaded = downloads.all()
        return entries.associate { entry ->
            val (ordered, progress) =
                grouped(
                    entry,
                    entry.snapshot.details.chapters,
                    saved[entry.identity].orEmpty().associateBy(ChapterProgress::chapter),
                    downloaded,
                )
            entry.libraryId to ReadingProgressBusinessService.summary(ordered, progress, canRead)
        }
    }

    fun statuses(
        userId: String,
        lookups: List<StatusLookup>,
    ): List<Set<ChapterStatus>> {
        val libraryIds = lookups.mapNotNull(StatusLookup::libraryId).toSet()
        val works = lookups.filter { it.libraryId == null }.mapNotNull(StatusLookup::work).toSet()
        val byLibraryId = library.entriesById(libraryIds)
        val byWork = library.entriesByWork(works)
        val resolved = statuses(userId, works - byWork.keys, byLibraryId.values + byWork.values)
        return lookups.map { lookup ->
            val entry = if (lookup.libraryId == null) byWork[lookup.work] else byLibraryId[lookup.libraryId]
            val work = entry?.identity ?: lookup.work?.takeIf { lookup.libraryId == null }
            val statuses = resolved[work]
            val chapterId = lookup.chapterId
            if (chapterId == null) {
                statuses?.work.orEmpty()
            } else {
                val identity = lookup.work ?: work
                val chapter = identity?.let { ChapterIdentity(it.sourceId, it.mangaId, chapterId) }
                statuses?.chapters?.get(chapter).orEmpty()
            }
        }
    }

    fun matchingLibraryIds(
        ids: List<String>,
        filter: StatusFilter,
    ): Set<String> =
        ids
            .zip(statuses(filter.userId, ids.map { StatusLookup(null, it, null) }))
            .filter { (_, statuses) -> filter.matches(statuses) }
            .mapTo(mutableSetOf()) { it.first }

    fun jobStatuses(
        userId: String,
        jobs: List<DownloadJob>,
    ): List<Set<ChapterStatus>> {
        val byLibraryId = library.entriesById(jobs.mapNotNull(DownloadJob::libraryId).toSet())
        val works = jobs.map { MangaIdentity(it.sourceId, it.mangaId) }
        val byWork = library.entriesByWork(works.toSet())
        val entries = jobs.zip(works).map { (job, work) -> byLibraryId[job.libraryId] ?: byWork[work] }
        val identities = jobs.map { ChapterIdentity(it.sourceId, it.mangaId, it.chapterId) }
        val canonicalWorks = works.zip(entries).map { (work, entry) -> entry?.identity ?: work }
        val known = canonicalWorks.zip(identities).groupBy({ it.first }, { it.second })
        val resolved = statuses(userId, canonicalWorks.toSet(), entries.filterNotNull(), known)
        return canonicalWorks.zip(identities).map { (work, chapter) -> resolved[work]?.chapters?.get(chapter).orEmpty() }
    }

    fun statuses(
        userId: String,
        works: Set<MangaIdentity>,
        entries: Collection<LibraryEntry>,
        knownChapters: Map<MangaIdentity, List<ChapterIdentity>> = emptyMap(),
    ): Map<MangaIdentity, WorkChapterStatuses> {
        if (works.isEmpty() && entries.isEmpty()) return emptyMap()
        val libraryWorks = entries.associateBy(LibraryEntry::identity)
        val identities = works + libraryWorks.keys
        val knownWorks = knownChapters.values.flatten().map { MangaIdentity(it.sourceId, it.mangaId) }
        val progress = store.works(userId, identities + knownWorks).associateBy(ChapterProgress::chapter)
        val progressByWork = progress.values.groupBy { MangaIdentity(it.chapter.sourceId, it.chapter.mangaId) }
        val allDownloads = downloads.all()
        val linkedDownloads = allDownloads.filter { it.libraryId != null }.groupBy { it.libraryId }
        val looseDownloads = allDownloads.filter { it.libraryId == null }.groupBy { MangaIdentity(it.sourceId, it.mangaId) }
        return identities.associateWith { work ->
            val entry = libraryWorks[work]
            val local = linkedDownloads[entry?.libraryId].orEmpty() + looseDownloads[entry?.binding ?: work].orEmpty()
            val saved = progressByWork[work].orEmpty().associateBy(ChapterProgress::chapter)
            val listed =
                entry?.snapshot?.details?.chapters ?: sources
                    .cachedDetails(work.sourceId, work.mangaId)
                    ?.details
                    ?.chapters
                    .orEmpty()
            val keys = ChapterKeyBusinessService.keys(entry?.chapters)
            val (shown, effective) = grouped(entry, listed, saved, local)
            val known =
                listed.map(ReadingProgressBusinessService::identity) +
                    entry?.chapters.orEmpty().map { ReadingProgressBusinessService.identity(it.chapter) } +
                    saved.keys + local.map { it.identity } + knownChapters[work].orEmpty()
            val byChapter =
                known.distinct().associateWith { identity ->
                    val current =
                        keys
                            .keyOf(identity)
                            ?.let(keys::current)
                            ?.chapter
                            ?.let(ReadingProgressBusinessService::identity) ?: identity
                    val state = effective[current]?.state ?: progress[identity]?.state
                    val downloaded = DownloadedChapterBusinessService.of(local, keys, identity, entry?.libraryId) != null
                    ChapterStatusBusinessService.statuses(state, downloaded)
                }
            val all = byChapter.values.flatten().toSet()
            WorkChapterStatuses(if (entry == null) all else libraryStatuses(shown, effective, ChapterStatus.DOWNLOADED in all), byChapter)
        }
    }

    /**
     * The statuses of a library work, read from the same [shown] chapters as its [libraryReading]
     * summary, so a work whose card has nothing left to read is never unread: another variant of a read
     * number, or a download or progress of a chapter it no longer lists, does not count.
     */
    private fun libraryStatuses(
        shown: List<Chapter>,
        progress: Map<ChapterIdentity, ChapterProgress>,
        downloaded: Boolean,
    ): Set<ChapterStatus> =
        buildSet {
            for (chapter in shown) {
                val state = progress[ReadingProgressBusinessService.identity(chapter)]?.state
                addAll(ChapterStatusBusinessService.statuses(state, false))
            }
            if (downloaded) add(ChapterStatus.DOWNLOADED)
        }

    fun chapter(
        userId: String,
        chapter: ChapterIdentity,
    ): ChapterProgress? = store.chapter(userId, chapter)

    fun savePosition(
        userId: String,
        chapter: ChapterIdentity,
        position: ReadingPosition,
        baseRevision: Long,
    ): ProgressSave =
        store.save(userId, chapter, ProgressChange.Position(position), revision(baseRevision), history(chapter)).also {
            if (it.historyChanged) historyChanged(userId)
            if (it.changed) statusChanged(userId)
        }

    fun complete(
        userId: String,
        chapter: ChapterIdentity,
        baseRevision: Long,
    ): ProgressSave {
        val result = store.save(userId, chapter, ProgressChange.Complete, revision(baseRevision), history(chapter))
        if (result.historyChanged) historyChanged(userId)
        if (result.changed) runCatching { completed(userId, chapter) }
        if (result.progress?.read == true) store.markRead(userId, variants(chapter))
        if (result.changed) statusChanged(userId)
        return result
    }

    /**
     * Records reading through OPDS, which carries no revision: [change] (a stream page's position, or
     * a completion by its last page or a whole CBZ download) applies over the progress as it is now,
     * by the same rules as the reader, so a first-page image never starts an unread chapter and a read
     * chapter ignores positions. A completion marks the other variants read and runs [completedFromOpds]
     * with what the key allows ([completion]).
     */
    fun recordFromOpds(
        userId: String,
        chapter: ChapterIdentity,
        change: ProgressChange,
        completion: OpdsCompletion,
    ): ProgressSave {
        require(change is ProgressChange.Position || change is ProgressChange.Complete)
        val result = store.save(userId, chapter, change, null, history(chapter))
        if (result.historyChanged) historyChanged(userId)
        if (change is ProgressChange.Complete) {
            if (result.changed) runCatching { completedFromOpds(userId, chapter, completion) }
            if (result.progress?.read == true) store.markRead(userId, variants(chapter))
        }
        if (result.changed) statusChanged(userId)
        return result
    }

    /** A manual mark always applies; an unread mark clears the position and keeps the history row. */
    fun mark(
        userId: String,
        chapter: ChapterIdentity,
        read: Boolean,
    ): ProgressSave {
        val result = store.save(userId, chapter, ProgressChange.Mark(read), null)
        // The other variants of the chapter number take the same mark.
        val others = variants(chapter)
        if (read) store.markRead(userId, others) else store.markUnread(userId, others)
        if (result.changed) runCatching { marked(userId, chapter, read) }
        if (result.changed && read) runCatching { markedRead(userId, listOf(chapter)) }
        if (result.changed) statusChanged(userId)
        return result
    }

    /** Marks every chapter before the anchor in the reader's order in one transaction. */
    fun markPreviousRead(
        userId: String,
        anchor: ChapterIdentity,
    ) {
        val work = MangaIdentity(anchor.sourceId, anchor.mangaId)
        val entry = library.entry(work) ?: library.resolve(work.sourceId, work.mangaId)
        val groups = entry?.let { ChapterVariantBusinessService.groups(it, of(it, downloads.all())) }
        val listed = groups?.let { ChapterVariantBusinessService.collapsed(it, anchor.chapterId) } ?: chapters(work)
        val ordered = ReaderChapterOrderBusinessService.ordered(listed)
        val identities = ordered.map(ReadingProgressBusinessService::identity)
        val index = identities.indexOf(anchor)
        if (index < 0) throw ReadingProgressRuleViolation(ReadingProgressRuleViolation.INVALID_CHAPTER)
        if (index > 0) {
            // Every variant of the chapters before the anchor.
            val before =
                identities.subList(0, index).flatMap { identity ->
                    listOf(identity) +
                        groups
                            ?.let { ChapterVariantBusinessService.otherVariants(it, identity.chapterId) }
                            .orEmpty()
                            .map(ReadingProgressBusinessService::identity)
                }
            val changed = store.markRead(userId, before)
            if (changed.isNotEmpty()) {
                statusChanged(userId)
                runCatching { marked(userId, identities[index - 1], true) }
                runCatching { markedRead(userId, changed.map { it.chapter }) }
            }
        }
    }

    /** After a library migration: read marks follow only chapters whose equivalence is certain. */
    fun carryOver(
        previous: List<Chapter>,
        next: List<Chapter>,
    ): Int {
        val equivalents = ReadingProgressBusinessService.equivalents(previous, next)
        return if (equivalents.isEmpty()) 0 else store.carryRead(equivalents)
    }

    /**
     * The listed chapters of a work, or none when the work is not known. A library work lists its
     * durable chapters without the superseded ones; any other work its cached catalog details.
     */
    fun chapters(work: MangaIdentity): List<Chapter> {
        val entry = library.entry(work) ?: library.resolve(work.sourceId, work.mangaId)
        val snapshot = entry?.snapshot ?: sources.cachedDetails(work.sourceId, work.mangaId)
        return snapshot?.details?.chapters.orEmpty()
    }

    /**
     * A library work's chapters with one per variant group, and the progress of each group's shown
     * variant: its own, or a later mark on another variant. Other works keep [chapters] and [saved].
     */
    private fun grouped(
        entry: LibraryEntry?,
        chapters: List<Chapter>,
        saved: Map<ChapterIdentity, ChapterProgress>,
        downloaded: List<DownloadedChapter>,
    ): Pair<List<Chapter>, Map<ChapterIdentity, ChapterProgress>> {
        entry ?: return chapters to saved
        val groups = ChapterVariantBusinessService.groups(entry, of(entry, downloaded))
        val progress = saved.toMutableMap()
        for (group in groups.filter { it.variants.size > 1 }) {
            val shown = ReadingProgressBusinessService.identity(group.shown)
            val others = group.others.mapNotNull { saved[ReadingProgressBusinessService.identity(it)] }
            ReadingProgressBusinessService.effective(shown, saved[shown], others)?.let { progress[shown] = it }
        }
        return ChapterVariantBusinessService.collapsed(groups) to progress
    }

    /** The downloaded chapters of [entry] among [downloaded]: linked to it, or of its bound work without a link. */
    private fun of(
        entry: LibraryEntry,
        downloaded: List<DownloadedChapter>,
    ): List<DownloadedChapter> {
        val binding = entry.binding
        return downloaded.filter {
            it.libraryId == entry.libraryId ||
                (it.libraryId == null && binding != null && it.sourceId == binding.sourceId && it.mangaId == binding.mangaId)
        }
    }

    /** The other current chapters of [chapter]'s library work with its canonical number. */
    private fun variants(chapter: ChapterIdentity): List<ChapterIdentity> {
        val entry = library.entry(MangaIdentity(chapter.sourceId, chapter.mangaId)) ?: library.resolve(chapter.sourceId, chapter.mangaId)
        entry ?: return emptyList()
        return ChapterVariantBusinessService
            .otherVariants(ChapterVariantBusinessService.groups(entry.snapshot.details.chapters), chapter.chapterId)
            .map(ReadingProgressBusinessService::identity)
    }

    /** Chapters of library works that their source no longer lists. */
    private fun unavailable(entries: List<LibraryEntry>): Set<ChapterIdentity> =
        entries
            .flatMap { entry ->
                entry.chapters.filter { !it.availableAtSource }.map { ReadingProgressBusinessService.identity(it.chapter) }
            }.toSet()

    /**
     * A chapter is readable from its downloaded chapter (in a library work of [entries], the one of
     * its chapter key, of any version) or from an installed source, unless the source no longer lists
     * it ([unavailable]).
     */
    fun readable(
        unavailable: Set<ChapterIdentity> = emptySet(),
        entries: List<LibraryEntry> = emptyList(),
    ): (Chapter) -> Boolean {
        val check = chapterReadability(entries)
        return { chapter ->
            val identity = ReadingProgressBusinessService.identity(chapter)
            check(identity, identity !in unavailable)
        }
    }

    internal fun chapterReadability(entries: List<LibraryEntry>): (ChapterIdentity, Boolean) -> Boolean {
        val keyOf =
            entries
                .flatMap { entry ->
                    entry.chapters.mapNotNull { chapter ->
                        chapter.key?.let {
                            ReadingProgressBusinessService.identity(chapter.chapter) to
                                it
                        }
                    }
                }.toMap()
        val known = keyOf.values.toSet()
        val all = downloads.all()
        val downloaded = all.mapTo(mutableSetOf()) { it.identity }
        val downloadedKeys =
            all.mapNotNullTo(mutableSetOf()) { chapter ->
                chapter.chapterKey?.takeIf { it in known }
                    ?: keyOf[chapter.identity]
            }
        val sourceReadable = mutableMapOf<String, Boolean>()
        return { identity, available ->
            identity in downloaded ||
                keyOf[identity]?.let { it in downloadedKeys } == true ||
                (
                    available &&
                        sourceReadable.getOrPut(identity.sourceId) { sources.readable(identity.sourceId) }
                )
        }
    }

    private fun revision(value: Long): Long {
        if (value < 0) {
            throw ReadingProgressRuleViolation(ReadingProgressRuleViolation.INVALID_REVISION)
        }
        return value
    }

    private fun history(chapter: ChapterIdentity): HistoryRecord? {
        val work = MangaIdentity(chapter.sourceId, chapter.mangaId)
        val entry = library.entry(work) ?: library.resolve(work.sourceId, work.mangaId) ?: return null
        val listed = entry.chapters.firstOrNull { ReadingProgressBusinessService.identity(it.chapter) == chapter }?.chapter
        return HistoryRecord(entry.libraryId, chapter, listed?.name, listed?.number, now())
    }

    private fun String.validId(): String {
        ChapterIdentity(this, this, this)
        return this
    }
}
