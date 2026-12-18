package app.mangahappiness.application.services

import app.mangahappiness.application.ReadingApiFailure
import app.mangahappiness.application.models.ArchiveImage
import app.mangahappiness.application.models.LibraryCandidate
import app.mangahappiness.application.models.OpdsArchive
import app.mangahappiness.application.models.OpdsChapter
import app.mangahappiness.application.models.OpdsChapterPage
import app.mangahappiness.application.models.OpdsCompletion
import app.mangahappiness.application.models.OpdsStreamedPage
import app.mangahappiness.application.models.OpdsWorkFeed
import app.mangahappiness.application.models.OpdsWorkPage
import app.mangahappiness.application.models.ReadableChapter
import app.mangahappiness.application.models.ReadingChapter
import app.mangahappiness.application.models.ReadingClient
import app.mangahappiness.application.models.ReadingWork
import app.mangahappiness.application.models.ServedImageEncoding
import app.mangahappiness.application.ports.ChapterArchives
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.application.stores.NsfwPreferenceStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.domain.models.apikey.OpdsAutomation
import app.mangahappiness.domain.models.download.ChapterGroup
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.library.Category
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.domain.models.progress.StreamImage
import app.mangahappiness.domain.services.OpdsAutomationBusinessService
import app.mangahappiness.domain.services.OpdsStreamBusinessService
import app.mangahappiness.domain.services.WorkNsfwBusinessService

/**
 * The OPDS catalog of a key owner's personal library: works by title, by personal category and by
 * search, the reading history, the chapter updates and each work's readable chapters, and the page
 * stream. Like the reading API it reads only local data and serves only verified downloads, through
 * [chapters] (so ids and versions are the reading API's). Unlike it, it hides NSFW works from every
 * list when the owner's "Ocultar NSFW no OPDS" is on (never from a direct link), and a streamed page
 * records progress, and triggers the automations the key chose, when the key allows it.
 */
class OpdsService(
    private val chapters: ReadableChapters,
    private val library: LibraryRepository,
    private val personal: PersonalLibraryStore,
    private val covers: LibraryCoverStore,
    private val progress: ReadingProgressService,
    private val history: ReadingHistoryService,
    private val updates: ChapterUpdateService,
    private val nsfw: NsfwPreferenceStore,
    private val conversion: RealTimeImageConversion?,
    private val readahead: ReadaheadService?,
    private val removal: () -> AutomaticRemovalService?,
    /** How long an OPDS opening of a chapter lasts for readahead, as long as a reader opening. */
    private val openingTtl: () -> Long,
    private val archives: ChapterArchives? = null,
    /** "Converter também as imagens dentro do CBZ" of the "Imagens" tab. */
    private val convertArchives: () -> Boolean = { true },
) {
    /** The owner's works sorted by title, matching [query] when given, one [page] (from 1) at a time. */
    fun library(
        client: ReadingClient,
        query: String?,
        page: Int,
    ): OpdsWorkPage {
        checkPage(page)
        val text = query?.trim()?.takeIf { it.isNotEmpty() }
        if (text != null && text.length > MAX_QUERY) throw ReadingApiFailure(ReadingApiFailure.INVALID_REQUEST)
        val needle = text?.let(::foldedLibraryTitle)
        return works(client, page) { needle == null || foldedLibraryTitle(it.title).contains(needle) }
    }

    /** The owner's personal categories, by name. */
    fun categories(client: ReadingClient): List<Category> = personal.categories(client.user.id).sortedBy { it.name.lowercase() }

    /** The owner's works in the personal category [categoryId]; another account's category is not found. */
    fun category(
        client: ReadingClient,
        categoryId: String,
        page: Int,
    ): Pair<Category, OpdsWorkPage> {
        checkPage(page)
        val category =
            personal.categories(client.user.id).firstOrNull { it.id == categoryId }
                ?: throw ReadingApiFailure(ReadingApiFailure.MANGA_NOT_FOUND)
        val members = personal.memberships(client.user.id).filterValues { categoryId in it }.keys
        return category to works(client, page) { it.libraryId in members }
    }

    /** One page of [libraryId]'s readable chapters in reading order, with the owner's progress. */
    fun work(
        client: ReadingClient,
        libraryId: String,
        page: Int,
    ): OpdsWorkFeed {
        checkPage(page)
        val entry = chapters.personalWork(client.user.id, libraryId) ?: throw ReadingApiFailure(ReadingApiFailure.MANGA_NOT_FOUND)
        val ordered = chapters.ordered(entry)
        val from = (page - 1) * PAGE_SIZE
        val slice = ordered.drop(from).take(PAGE_SIZE)
        return OpdsWorkFeed(
            ReadingWork(entry, covers.cover(entry.libraryId)),
            slice.map { chapter(client, entry, it, null) },
            page,
            from + PAGE_SIZE < ordered.size,
        )
    }

    /** The owner's reading history, most recent first, from [cursor]; NSFW works hidden as the owner chose. */
    fun history(
        client: ReadingClient,
        cursor: String?,
    ): OpdsChapterPage {
        val hide = nsfw.hideNsfwOpds(client.user.id)
        val readable = Readable()
        val collected = mutableListOf<OpdsChapter>()
        var next = cursor
        do {
            val page = history.page(client.user.id, next, PAGE_SIZE)
            val entries = library.entriesById(page.entries.map { it.libraryId }.toSet())
            page.entries.forEach { record ->
                val entry = entries[record.libraryId] ?: return@forEach
                if (hide && WorkNsfwBusinessService.effective(entry)) return@forEach
                val found = readable.find(entry) { chapters.progressIdentity(entry, it) == record.chapter }
                collected +=
                    if (found != null) {
                        chapter(client, entry, found, record.readAt)
                    } else {
                        OpdsChapter(
                            entry.libraryId,
                            record.title,
                            null,
                            record.chapterName ?: record.chapter.chapterId,
                            record.chapterNumber,
                            record.readAt,
                            0,
                            record.state,
                            null,
                            null,
                            null,
                            null,
                        )
                    }
            }
            next = page.nextCursor
        } while (next != null && collected.size < PAGE_SIZE)
        return OpdsChapterPage(collected, next)
    }

    /** The chapter updates of the owner's personal library, newest first, from [cursor]. */
    fun updates(
        client: ReadingClient,
        cursor: String?,
    ): OpdsChapterPage {
        val hide = nsfw.hideNsfwOpds(client.user.id)
        val readable = Readable()
        val collected = mutableListOf<OpdsChapter>()
        var next = cursor
        do {
            val page = updates.page(client.user.id, next, PAGE_SIZE, emptySet())
            val entries = library.entriesById(page.items.map { it.libraryId }.toSet())
            page.items.forEach { item ->
                val entry = entries[item.libraryId] ?: return@forEach
                if (hide && WorkNsfwBusinessService.effective(entry)) return@forEach
                val found = readable.find(entry) { it.group == ChapterGroup.Keyed(item.chapterKey) }
                collected +=
                    if (found != null) {
                        chapter(client, entry, found, item.discoveredAt)
                    } else {
                        val identity = ChapterIdentity(item.sourceId, item.mangaId, item.chapterId)
                        val listed = entry.chapter(item.chapterId)?.chapter
                        OpdsChapter(
                            entry.libraryId,
                            item.workTitle,
                            null,
                            item.chapterName,
                            listed?.number,
                            item.discoveredAt,
                            0,
                            progress.chapter(client.user.id, identity)?.state ?: ReadingState.UNREAD,
                            null,
                            null,
                            null,
                            null,
                        )
                    }
            }
            next = page.nextCursor
        } while (next != null && collected.size < PAGE_SIZE)
        return OpdsChapterPage(collected, next)
    }

    /**
     * Image [index] (from 0) of [chapterId] in content version [version], as the OPDS rule serves it.
     * A version that is no longer current or an index out of the chapter is `PAGE_NOT_FOUND`. Throws
     * [InterruptedException] when the thread is interrupted while the image waits for a conversion.
     */
    @Throws(InterruptedException::class)
    fun page(
        client: ReadingClient,
        chapterId: String,
        version: String,
        index: Int,
    ): OpdsStreamedPage {
        val owner = client.user.id
        val selected = chapters.selected(owner, chapterId)
        val served = chapters.served(selected, ImageConsumer.OPDS)
        if (ReadableChapters.version(selected.download, selected.images, served) != version || index !in selected.images.indices) {
            throw ReadingApiFailure(ReadingApiFailure.PAGE_NOT_FOUND)
        }
        val source = chapters.source(selected.download, index, selected.images[index])
        val content =
            (if (conversion == null) source.open() else conversion.serve(ImageConsumer.OPDS, source))
                ?: throw ReadingApiFailure(ReadingApiFailure.PAGE_NOT_FOUND)
        return OpdsStreamedPage(content) { streamed(client, chapterId, selected, index) }
    }

    /** Records image [index] of [selected] as reading progress, and what it triggers, when the key allows it. */
    private fun streamed(
        client: ReadingClient,
        chapterId: String,
        selected: ReadableChapter,
        index: Int,
    ) {
        val options = client.opds
        if (!options.recordProgress) return
        val libraryId = ReadableChapters.decode(chapterId)?.libraryId ?: return
        val entry = chapters.personalWork(client.user.id, libraryId) ?: return
        val identity = chapters.progressIdentity(entry, selected)
        val images = selected.images.map { StreamImage(it.sourcePage, it.part) }
        val automations = options.automations
        if (OpdsAutomation.Readahead in automations) {
            runCatching {
                readahead?.onStreamPage(client.user.id, client.user.role, identity, images.size, index, openingTtl())
            }
        }
        if (OpdsAutomation.Removal in automations) runCatching { removal()?.streamed(client.user.id, identity) }
        val change =
            if (OpdsStreamBusinessService.isLast(images, index)) {
                ProgressChange.Complete
            } else {
                ProgressChange.Position(OpdsStreamBusinessService.position(images, index))
            }
        progress.recordFromOpds(client.user.id, identity, change, completion(client))
    }

    /**
     * The whole chapter [chapterId] as a CBZ of the key's media type. When the images inside a CBZ
     * follow the OPDS rule ("Converter também as imagens dentro do CBZ") and the rule converts a page,
     * or when the output is a folder, a CBZ is written on the fly, converting each page that needs it
     * as the stream would serve it; otherwise the stored CBZ goes as it is.
     */
    fun archive(
        client: ReadingClient,
        chapterId: String,
    ): OpdsArchive {
        val owner = client.user.id
        val selected = chapters.selected(owner, chapterId)
        val sink = archives ?: throw ReadingApiFailure(ReadingApiFailure.CHAPTER_NOT_FOUND)
        val entry =
            ReadableChapters.decode(chapterId)?.libraryId?.let { chapters.personalWork(owner, it) }
                ?: throw ReadingApiFailure(ReadingApiFailure.CHAPTER_NOT_FOUND)
        val convert = conversion != null && convertArchives()
        val served =
            if (convert) {
                chapters.served(
                    selected,
                    ImageConsumer.OPDS,
                )
            } else {
                selected.images.map { ServedImageEncoding(it.contentType, "") }
            }
        val name = fileName(title(entry), chapters.chapter(entry, selected))
        val mediaType = client.opds.cbzMediaType.mediaType
        if (served.none { it.converted }) {
            sink.stored(selected.download)?.let { return OpdsArchive(mediaType, name, it, null) }
        }
        val images =
            selected.images.indices.asSequence().map { index ->
                val source = chapters.source(selected.download, index, selected.images[index])
                ArchiveImage("%06d__%06d.%s".format(index + 1, 1, extension(served[index].contentType))) {
                    val content = (if (convert) conversion.serve(ImageConsumer.OPDS, source) else source.open())
                    content?.input ?: throw ReadingApiFailure(ReadingApiFailure.CHAPTER_NOT_FOUND)
                }
            }
        return OpdsArchive(mediaType, name, null) { output, cancelled -> sink.write(selected.download, output, cancelled, images) }
    }

    /** Completes [chapterId] for the owner after its whole CBZ was sent, when the key marks downloads read. */
    fun downloaded(
        client: ReadingClient,
        chapterId: String,
    ) {
        if (!client.opds.markReadOnDownload) return
        val libraryId = ReadableChapters.decode(chapterId)?.libraryId ?: return
        val entry = chapters.personalWork(client.user.id, libraryId) ?: return
        val selected = runCatching { chapters.selected(client.user.id, chapterId) }.getOrNull() ?: return
        progress.recordFromOpds(client.user.id, chapters.progressIdentity(entry, selected), ProgressChange.Complete, completion(client))
    }

    private fun completion(client: ReadingClient): OpdsCompletion {
        val automations = client.opds.automations
        return OpdsCompletion(
            OpdsAutomation.Removal in automations,
            OpdsAutomationBusinessService.trackerConnections(automations),
        )
    }

    /**
     * One page of the owner's works that [matches] accepts, in title order. They are chosen, ordered
     * and paged from database columns only; only the works of the page are read whole, for their
     * entries, and their covers come from the records without looking at the files.
     */
    private fun works(
        client: ReadingClient,
        page: Int,
        matches: (LibraryCandidate) -> Boolean,
    ): OpdsWorkPage {
        val hide = nsfw.hideNsfwOpds(client.user.id)
        val matching =
            personal
                .candidates(client.user.id)
                .filter { matches(it) && !(hide && it.nsfw) }
                .sortedWith(compareBy<LibraryCandidate>({ foldedLibraryTitle(it.title) }, { it.title }, { it.libraryId }))
        val from = (page - 1) * PAGE_SIZE
        val slice = matching.drop(from).take(PAGE_SIZE).map { it.libraryId }
        val entries = library.entriesById(slice)
        val stored = if (slice.isEmpty()) emptyMap() else covers.recorded(slice)
        return OpdsWorkPage(
            slice.mapNotNull { id -> entries[id]?.let { ReadingWork(it, stored[id]) } },
            page,
            from + PAGE_SIZE < matching.size,
        )
    }

    private fun chapter(
        client: ReadingClient,
        entry: LibraryEntry,
        selected: ReadableChapter,
        date: Long?,
    ): OpdsChapter {
        val summary = chapters.chapter(entry, selected)
        val saved = progress.chapter(client.user.id, chapters.progressIdentity(entry, selected))
        val images = selected.images.map { StreamImage(it.sourcePage, it.part) }
        val position = saved?.position
        val lastRead = position?.let { OpdsStreamBusinessService.index(images, it) }?.plus(1)
        val served = chapters.served(selected, ImageConsumer.OPDS)
        return OpdsChapter(
            entry.libraryId,
            title(entry),
            summary.id,
            summary.name,
            summary.number,
            date ?: summary.downloadedAt,
            summary.pageCount,
            saved?.state ?: ReadingState.UNREAD,
            lastRead,
            saved?.updatedAt?.takeIf { lastRead != null },
            ReadableChapters.version(selected.download, selected.images, served),
            // A chapter whose output no longer matches its manifest is listed without pages to stream.
            served.firstOrNull()?.contentType?.takeIf { it in STREAM_TYPES } ?: STREAM_FALLBACK,
        )
    }

    /** The readable chapters of each work, listed at most once per request. */
    private inner class Readable {
        private val byWork = mutableMapOf<String, List<ReadableChapter>>()

        fun find(
            entry: LibraryEntry,
            predicate: (ReadableChapter) -> Boolean,
        ): ReadableChapter? = byWork.getOrPut(entry.libraryId) { chapters.ordered(entry) }.firstOrNull(predicate)
    }

    private fun fileName(
        work: String,
        chapter: ReadingChapter,
    ): String {
        val name = chapter.name.ifBlank { chapter.number.orEmpty() }
        val clean = "$work - $name".replace(UNSAFE_NAME, "_").trim().take(MAX_NAME).ifBlank { "chapter" }
        return "$clean.cbz"
    }

    private fun extension(contentType: String): String =
        when (contentType.substringBefore(';').trim().lowercase()) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/avif" -> "avif"
            else -> "jpg"
        }

    private fun checkPage(page: Int) {
        if (page !in 1..MAX_PAGE) throw ReadingApiFailure(ReadingApiFailure.INVALID_REQUEST)
    }

    private fun title(entry: LibraryEntry) = entry.snapshot.details.manga.title

    companion object {
        /** Entries per feed page. */
        const val PAGE_SIZE = 50
        private const val MAX_PAGE = 100_000
        private const val MAX_QUERY = 200

        /** The image types OPDS-PSE allows on a stream link; any other is announced as JPEG. */
        private val STREAM_TYPES = setOf("image/jpeg", "image/png", "image/gif")
        private const val STREAM_FALLBACK = "image/jpeg"
        private val UNSAFE_NAME = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")
        private const val MAX_NAME = 180
    }
}
