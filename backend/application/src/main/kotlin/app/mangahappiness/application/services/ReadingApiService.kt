package app.mangahappiness.application.services

import app.mangahappiness.application.ReadingApiFailure
import app.mangahappiness.application.models.CoverContent
import app.mangahappiness.application.models.LibraryCandidate
import app.mangahappiness.application.models.OutputImage
import app.mangahappiness.application.models.ReadableChapter
import app.mangahappiness.application.models.ReaderImageContent
import app.mangahappiness.application.models.ReadingCatalog
import app.mangahappiness.application.models.ReadingChapter
import app.mangahappiness.application.models.ReadingPage
import app.mangahappiness.application.models.ReadingPages
import app.mangahappiness.application.models.ReadingWork
import app.mangahappiness.application.models.ReadingWorkSummary
import app.mangahappiness.application.models.RealTimeImageSource
import app.mangahappiness.application.models.ServedImageEncoding
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.ChapterGroup
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.library.ChapterKeys
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.ChapterKeyBusinessService
import app.mangahappiness.domain.services.DownloadedChapterBusinessService
import app.mangahappiness.domain.services.ReaderChapterOrderBusinessService
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Base64
import java.util.HexFormat

/**
 * The reading API: the key owner’s library and the chapters it can read from verified
 * downloads, for external clients. Everything comes from local data: persisted library metadata,
 * stored covers and the final outputs the platform produced. Nothing here contacts a source, reads
 * online, opens an intervention or admits a download, and nothing changes reading progress.
 *
 * A chapter belongs to a work through the library link of its downloaded chapter. A downloaded
 * chapter without a link to a present work (one made before links existed) belongs to the single
 * present work bound to, listing or aliased by its upstream work; when that is ambiguous it belongs
 * to none. Titles and displayed numbers never decide it.
 *
 * A chapter of the work is listed once per chapter key, with its downloaded chapter (of any version
 * of it) while its output validates against its manifest; its public id derives from the key, so it
 * survives the source changing the chapter's ID. A downloaded chapter without a key in the work is
 * listed by its source identity, as before the keys. Ids issued before the keys (`c…`) resolve to the
 * chapter of the same key. The content version derives from the downloaded chapter's id and its
 * served images, never from whether the output is a folder or a CBZ, and `downloadedAt` is when it
 * was registered, which for a download is its job's completion.
 *
 * Pages are served through [conversion] for the reading API ([ImageConsumer.READING_API], downloaded
 * images only): the page list announces the type each page is served in, decided from its manifest
 * entry without converting it, and the version adds the encoding of every converted page, so a rule
 * change that changes how a page is served gives a new version and refuses older page links. A page
 * whose conversion fails is served as stored, with its real type.
 */
class ReadingApiService(
    private val library: LibraryRepository,
    private val covers: LibraryCoverStore,
    private val downloads: DownloadedChapterStore,
    private val outputs: ChapterOutputReader,
    private val personal: PersonalLibraryStore,
    /** The real-time conversion; without it every page is served as stored. */
    private val conversion: RealTimeImageConversion? = null,
) {
    private val chapters = ReadableChapters(library, downloads, outputs, personal, conversion)

    /**
     * One [page] of [owner]'s works in a stable order, matching [query] when given; with
     * [downloadedOnly], only the works that own a downloaded chapter, decided from the records without
     * opening outputs, before paginating. Everything comes from database columns: no work's snapshot
     * is parsed and no file is looked at, covers included.
     */
    fun catalog(
        owner: String,
        query: String?,
        page: Int,
        size: Int,
        downloadedOnly: Boolean = false,
    ): ReadingCatalog {
        if (page !in 1..MAX_PAGE || size !in 1..MAX_SIZE) throw ReadingApiFailure(ReadingApiFailure.INVALID_REQUEST)
        val text = query?.trim()?.takeIf { it.isNotEmpty() }
        if (text != null && text.length > MAX_QUERY) throw ReadingApiFailure(ReadingApiFailure.INVALID_REQUEST)
        val needle = text?.let(::foldedLibraryTitle)
        val titled = personal.candidates(owner).filter { needle == null || foldedLibraryTitle(it.title).contains(needle) }
        val downloaded = if (downloadedOnly) chapters.withDownloadedChapters(titled.map { it.libraryId }) else null
        val matching =
            titled
                .filter { downloaded == null || it.libraryId in downloaded }
                .sortedWith(compareBy<LibraryCandidate>({ foldedLibraryTitle(it.title) }, { it.title }, { it.libraryId }))
        val from = (page - 1).toLong() * size
        val slice = if (from >= matching.size) emptyList() else matching.subList(from.toInt(), minOf(matching.size, from.toInt() + size))
        val stored = if (slice.isEmpty()) emptyMap() else covers.recorded(slice.map { it.libraryId })
        return ReadingCatalog(
            slice.map { ReadingWorkSummary(it.libraryId, it.title, it.nsfw, stored[it.libraryId]) },
            page,
            size,
            from + size < matching.size,
        )
    }

    fun work(
        owner: String,
        libraryId: String,
    ): ReadingWork {
        val entry = entry(owner, libraryId)
        return ReadingWork(entry, covers.cover(entry.libraryId))
    }

    /** The local copy of the work's cover; a work without one has no cover here. */
    fun cover(
        owner: String,
        libraryId: String,
    ): CoverContent {
        val entry = entry(owner, libraryId)
        val stored = covers.cover(entry.libraryId) ?: throw ReadingApiFailure(ReadingApiFailure.COVER_NOT_FOUND)
        val input = covers.open(stored) ?: throw ReadingApiFailure(ReadingApiFailure.COVER_NOT_FOUND)
        return CoverContent(stored.contentType, stored.bytes, stored.sha256) { input }
    }

    /** The downloaded chapters of a work in reading order, from the records: no output is opened. */
    fun chapters(
        owner: String,
        libraryId: String,
    ): List<ReadingChapter> {
        val entry = entry(owner, libraryId)
        return chapters.ordered(entry).map { chapters.chapter(entry, it) }
    }

    fun pages(
        owner: String,
        chapterId: String,
    ): ReadingPages {
        val selected = chapters.selected(owner, chapterId)
        val served = served(selected)
        val version = ReadableChapters.version(selected.download, selected.images, served)
        return ReadingPages(
            chapterId,
            version,
            selected.images.mapIndexed {
                index,
                image,
                ->
                ReadingPage("$version-$index", index, image.width, image.height, served[index].contentType)
            },
        )
    }

    /**
     * Opens one image of the output currently selected for the chapter, served as the current rules
     * give it (converted, or as stored). A page of a version that was removed or replaced, or whose
     * served encodings changed with the rules, is `STALE_PAGE`; the client asks for the page list
     * again. Throws [InterruptedException] when the thread is interrupted while the page waits for a
     * conversion slot or converts.
     */
    @Throws(InterruptedException::class)
    fun image(
        owner: String,
        chapterId: String,
        pageId: String,
    ): ReaderImageContent {
        val match = PAGE_ID.matchEntire(pageId) ?: throw ReadingApiFailure(ReadingApiFailure.PAGE_NOT_FOUND)
        val (version, position) = match.destructured
        val index = position.toIntOrNull() ?: throw ReadingApiFailure(ReadingApiFailure.PAGE_NOT_FOUND)
        val selected = chapters.selected(owner, chapterId)
        if (ReadableChapters.version(selected.download, selected.images, served(selected)) != version) {
            throw ReadingApiFailure(ReadingApiFailure.STALE_PAGE)
        }
        if (index !in selected.images.indices) throw ReadingApiFailure(ReadingApiFailure.PAGE_NOT_FOUND)
        val source = chapters.source(selected.download, index, selected.images[index])
        val content = if (conversion == null) source.open() else conversion.serve(ImageConsumer.READING_API, source)
        return content ?: throw ReadingApiFailure(ReadingApiFailure.STALE_PAGE)
    }

    private fun entry(
        owner: String,
        libraryId: String,
    ): LibraryEntry = chapters.personalWork(owner, libraryId) ?: throw ReadingApiFailure(ReadingApiFailure.MANGA_NOT_FOUND)

    private fun served(selected: ReadableChapter) = chapters.served(selected, ImageConsumer.READING_API)

    private fun title(entry: LibraryEntry) = entry.snapshot.details.manga.title

    private companion object {
        const val MAX_PAGE = 100_000
        const val MAX_SIZE = 100
        const val MAX_QUERY = 200
        val PAGE_ID = Regex("([0-9a-f]{16})-([0-9]{1,6})")
    }
}
