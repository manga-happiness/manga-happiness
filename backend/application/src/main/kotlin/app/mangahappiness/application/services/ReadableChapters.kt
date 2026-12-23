package app.mangahappiness.application.services

import app.mangahappiness.application.ReadingApiFailure
import app.mangahappiness.application.models.OutputImage
import app.mangahappiness.application.models.ReadableChapter
import app.mangahappiness.application.models.ReadingChapter
import app.mangahappiness.application.models.RealTimeImageSource
import app.mangahappiness.application.models.ServedImageEncoding
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.application.stores.DownloadedChapterStore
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
 * The chapters of a personal library work that can be read from verified downloads, shared by the
 * reading API and the OPDS catalog so both list, identify and version them the same way.
 *
 * A chapter belongs to a work through the library link of its downloaded chapter. A downloaded
 * chapter without a link to a present work (one made before links existed) belongs to the single
 * present work bound to, listing or aliased by its upstream work; when that is ambiguous it belongs
 * to none. Titles and displayed numbers never decide it.
 *
 * A chapter of the work is listed once per chapter key, with its downloaded chapter (of any version
 * of it), from the records alone: listing never opens an output. Its output's structure is checked
 * when its pages are read, and a chapter whose output no longer matches it has no pages to read
 * (it is reported then, never hidden from the list). Its public id derives from the key, so it
 * survives the source changing the chapter's ID and the work migrating; the ids of the other variants
 * of a number read its one download. A downloaded chapter without a key in the work is
 * listed by its source identity, as before the keys. Ids issued before the keys (`c…`) resolve to the
 * chapter of the same key. The content version derives from the downloaded chapter's id and its
 * served images, never from whether the output is a folder or a CBZ.
 */
class ReadableChapters(
    private val library: LibraryRepository,
    private val downloads: DownloadedChapterStore,
    private val outputs: ChapterOutputReader,
    private val personal: PersonalLibraryStore,
    /** The real-time conversion; without it every page is served as stored. */
    private val conversion: RealTimeImageConversion? = null,
) {
    /** How each page of [selected] is served to [consumer], decided without converting it. */
    fun served(
        selected: ReadableChapter,
        consumer: ImageConsumer,
    ): List<ServedImageEncoding> =
        selected.images.mapIndexed { index, image ->
            conversion?.announce(consumer, source(selected.download, index, image))
                ?: ServedImageEncoding(image.contentType, "")
        }

    /** The image at [index] of [download], for the real-time conversion. */
    fun source(
        download: DownloadedChapter,
        index: Int,
        image: OutputImage,
    ) = RealTimeImageSource.Downloaded(image) { outputs.open(download, index) }

    /** The work [libraryId] when it is in [owner]'s personal library. */
    fun personalWork(
        owner: String,
        libraryId: String,
    ): LibraryEntry? = if (personal.contains(owner, libraryId)) library.entryById(libraryId) else null

    /** The chapter [chapterId] of a work of [owner]'s personal library, with its verified output. */
    fun selected(
        owner: String,
        chapterId: String,
    ): ReadableChapter {
        val decoded = decode(chapterId) ?: throw ReadingApiFailure(ReadingApiFailure.CHAPTER_NOT_FOUND)
        val entry = personalWork(owner, decoded.libraryId) ?: throw ReadingApiFailure(ReadingApiFailure.CHAPTER_NOT_FOUND)
        val owned = owned(entry)
        val group =
            when (val chapter = decoded.chapter) {
                is ChapterGroup.Keyed -> {
                    chapter
                }

                // An id issued before the keys names a version: it resolves to that version's chapter key.
                is ChapterGroup.Unkeyed -> {
                    DownloadedChapterBusinessService.of(owned, keys(entry), chapter.identity, entry.libraryId)?.group ?: chapter
                }
            }
        downloaded(owned, group)[group]?.let { return it }
        // Another variant of the number may be the one downloaded now: the ids of all of them read it.
        val current = (group as? ChapterGroup.Keyed)?.let { keys(entry).current(it.key) }?.let { ChapterNumber.of(it.chapter)?.text }
        val same = current?.let { DownloadedChapterBusinessService.ofNumber(owned, entry.libraryId, it) }?.group
        return same?.let { downloaded(owned, it)[it] } ?: throw ReadingApiFailure(ReadingApiFailure.CHAPTER_NOT_FOUND)
    }

    private fun keys(entry: LibraryEntry): ChapterKeys = ChapterKeyBusinessService.keys(entry.chapters)

    /** The downloaded chapters that belong to [entry]: its own and the unlinked ones it owns, never the server's others. */
    private fun owned(entry: LibraryEntry): List<DownloadedChapter> {
        val ownership = Ownership()
        return downloads.linkedOrUnlinked(entry.libraryId).filter { ownership.owns(entry, it) }
    }

    /** The chapters of [entry] in reading order, from the records; each reads its output only when its images are used. */
    fun ordered(entry: LibraryEntry): List<ReadableChapter> =
        ordered(
            entry,
            owned(entry).associate { download ->
                download.group to ReadableChapter(download.group, download) { outputs.images(download).orEmpty() }
            },
        )

    /**
     * The [libraryIds] that own a downloaded chapter, by the same ownership as [ordered], decided
     * from the records in one read and without opening any output, as [ordered] lists them.
     */
    fun withDownloadedChapters(libraryIds: Collection<String>): Set<String> {
        if (libraryIds.isEmpty()) return emptySet()
        val works = downloads.downloadedWorks()
        val ownership = Ownership()
        // A link always names a present work: the database refuses to delete a linked one.
        val owners = works.linked + works.unlinked.mapNotNull(ownership::unlinkedOwner)
        return libraryIds.filterTo(mutableSetOf()) { it in owners }
    }

    private fun downloaded(
        owned: List<DownloadedChapter>,
        only: ChapterGroup?,
    ): Map<ChapterGroup, ReadableChapter> =
        owned
            .filter { only == null || it.group == only }
            .mapNotNull { download ->
                outputs.images(download)?.takeIf { it.isNotEmpty() }?.let { ReadableChapter(download.group, download, it) }
            }.associateBy { it.group }

    /**
     * Which work a completed download belongs to: the one its link records (a link always names a
     * present work: the database refuses to delete a linked one), or, without a link, the single
     * present work bound to, listing or aliased by the download's upstream work. The library is read
     * only when an unlinked download is examined, once per instance.
     */
    private inner class Ownership {
        private val present by lazy { library.library() }
        private val unlinked = mutableMapOf<MangaIdentity, String?>()

        fun owns(
            entry: LibraryEntry,
            download: DownloadedChapter,
        ): Boolean {
            val linked = download.libraryId
            if (linked != null) return linked == entry.libraryId
            return unlinkedOwner(MangaIdentity(download.sourceId, download.mangaId)) == entry.libraryId
        }

        /** The single present work that owns the unlinked downloads of [identity], if any. */
        fun unlinkedOwner(identity: MangaIdentity): String? = unlinked.getOrPut(identity) { owner(identity) }

        private fun owner(identity: MangaIdentity): String? {
            val aliased = library.resolve(identity.sourceId, identity.mangaId)?.libraryId?.takeIf { it != identity.mangaId }
            return present
                .filter { it.binding == identity || it.identity == identity }
                .map { it.libraryId }
                .plus(listOfNotNull(aliased))
                .distinct()
                .singleOrNull()
        }
    }

    /**
     * Reading order: the work's durable chapter order (the current version of each chapter key), then
     * downloads it does not list, numbered chapters by number.
     */
    private fun ordered(
        entry: LibraryEntry,
        downloaded: Map<ChapterGroup, ReadableChapter>,
    ): List<ReadableChapter> {
        val keys = keys(entry)
        val byChapter = mutableMapOf<Chapter, ReadableChapter>()
        for (selected in downloaded.values) {
            val group = selected.group
            val chapter =
                when (group) {
                    is ChapterGroup.Keyed -> keys.current(group.key)?.chapter
                    is ChapterGroup.Unkeyed -> entry.chapters.firstOrNull { identity(it.chapter) == group.identity }?.chapter
                } ?: continue
            byChapter[chapter] = selected
        }
        // Variants of one chapter number are listed once: the one downloaded last.
        val hidden = mutableSetOf<ReadableChapter>()
        byChapter.entries
            .filter { (chapter, _) -> ChapterNumber.of(chapter) != null }
            .groupBy { (chapter, _) -> checkNotNull(ChapterNumber.of(chapter)).value.stripTrailingZeros() }
            .values
            .forEach { variants ->
                val kept = variants.maxBy { (_, selected) -> selected.download.createdAt }
                variants.filter { it != kept }.forEach { (chapter, selected) ->
                    hidden += selected
                    byChapter.remove(chapter)
                }
            }
        val extra =
            downloaded.values
                .filter { it !in byChapter.values && it !in hidden }
                .sortedWith(compareByDescending<ReadableChapter> { it.download.createdAt }.thenByDescending { it.download.id })
                .onEach { byChapter[fromDownload(it)] = it }
                .map(::fromDownload)
        val listed = entry.chapters.map { it.chapter }.filter { it in byChapter }
        return ReaderChapterOrderBusinessService.ordered(listed + extra).map { byChapter.getValue(it) }
    }

    /** The public summary of [selected], a chapter of [entry]. */
    fun chapter(
        entry: LibraryEntry,
        selected: ReadableChapter,
    ): ReadingChapter {
        val listed = listed(entry, selected)
        val download = selected.download
        return ReadingChapter(
            encode(entry.libraryId, selected.group),
            listed?.name ?: download.chapterName,
            listed?.number ?: download.chapterNumber,
            listed?.uploadedAt,
            download.createdAt,
            download.fileCount,
        )
    }

    /** The chapter of [entry]'s list that [selected] reads, or null when the list lacks it. */
    fun listed(
        entry: LibraryEntry,
        selected: ReadableChapter,
    ): Chapter? =
        when (val group = selected.group) {
            is ChapterGroup.Keyed -> keys(entry).current(group.key)?.chapter
            is ChapterGroup.Unkeyed -> entry.chapters.firstOrNull { identity(it.chapter) == group.identity }?.chapter
        }

    /** The identity reading progress keeps for [selected]: its listed chapter's, else its download's. */
    fun progressIdentity(
        entry: LibraryEntry,
        selected: ReadableChapter,
    ): ChapterIdentity =
        listed(entry, selected)?.let(::identity)
            ?: selected.download.let { ChapterIdentity(it.sourceId, it.mangaId, it.chapterId) }

    private fun fromDownload(selected: ReadableChapter): Chapter =
        selected.download.let { Chapter(SourceReference(it.sourceId, it.chapterId, "{}"), it.mangaId, it.chapterName, it.chapterNumber) }

    private fun identity(chapter: Chapter) = ChapterIdentity(chapter.reference.sourceId, chapter.mangaId, chapter.reference.id)

    companion object {
        private const val MAX_ID = 512
        private val CHAPTER_ID = Regex("[ck][A-Za-z0-9_-]{1,4096}")

        /** A public chapter id read back: the entry and the chapter it names. */
        class Decoded(
            val libraryId: String,
            val chapter: ChapterGroup,
        )

        /**
         * The opaque public chapter id: `k` with the entry and the chapter key, or, for a download
         * whose chapter has no key in the work, `c` with the entry and the chapter's full identity.
         */
        fun encode(
            libraryId: String,
            chapter: ChapterGroup,
        ): String {
            val (prefix, parts) =
                when (chapter) {
                    is ChapterGroup.Keyed -> {
                        "k" to listOf(libraryId, chapter.key)
                    }

                    is ChapterGroup.Unkeyed -> {
                        "c" to listOf(libraryId, chapter.identity.sourceId, chapter.identity.mangaId, chapter.identity.chapterId)
                    }
                }
            val joined = parts.joinToString("\u0000")
            return prefix + Base64.getUrlEncoder().withoutPadding().encodeToString(joined.toByteArray(StandardCharsets.UTF_8))
        }

        fun decode(id: String): Decoded? {
            if (!CHAPTER_ID.matches(id)) return null
            val decoded =
                runCatching {
                    StandardCharsets.UTF_8
                        .newDecoder()
                        .decode(java.nio.ByteBuffer.wrap(Base64.getUrlDecoder().decode(id.substring(1))))
                        .toString()
                }.getOrNull() ?: return null
            val parts = decoded.split('\u0000')
            if (parts.any { it.isBlank() || it.length > MAX_ID }) return null
            val chapter =
                when {
                    id.startsWith("k") && parts.size == 2 -> ChapterGroup.Keyed(parts[1])
                    id.startsWith("c") && parts.size == 4 -> ChapterGroup.Unkeyed(ChapterIdentity(parts[1], parts[2], parts[3]))
                    else -> return null
                }
            if (encode(parts[0], chapter) != id) return null
            return Decoded(parts[0], chapter)
        }

        /**
         * The content version of an output: its downloaded chapter (whose id is that of the job that
         * produced it, so migrated versions keep their value) and every served image (checksum, stored
         * type and size, and the token of the encoding it is served in when it is converted), without
         * paths and without the container: the same chapter as a folder or a CBZ has the same version,
         * and so the same page ids. A page served as stored adds no token, so without a rule that
         * converts a page the version is the one from before real-time conversions.
         */
        fun version(
            download: DownloadedChapter,
            images: List<OutputImage>,
            served: List<ServedImageEncoding>,
        ): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("v2\u0000${download.id}".toByteArray(StandardCharsets.UTF_8))
            images.forEachIndexed { index, it ->
                val token = served[index].token
                val encoding = if (token.isEmpty()) "" else ":$token"
                digest.update(
                    "\u0000${it.checksum}:${it.contentType}:${it.width}x${it.height}$encoding".toByteArray(StandardCharsets.UTF_8),
                )
            }
            return HexFormat.of().formatHex(digest.digest()).take(16)
        }
    }
}
