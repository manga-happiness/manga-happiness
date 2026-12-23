package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.ChapterPlace
import app.mangahappiness.domain.models.download.DownloadCandidate
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.library.ChapterKeys
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.progress.ChapterIdentity

/**
 * Rules of downloaded chapters: which one a chapter reads, which one a new download replaces, the
 * effective chapter key they keep and where a recorded output lies in the output layout.
 */
object DownloadedChapterBusinessService {
    /**
     * The effective key of a download of [identity] in the work of [keys], recorded with [recorded]:
     * the recorded key when the list has it, else the key of the listed version with that identity;
     * null outside the library or for a chapter the list does not have.
     */
    fun keyOf(
        keys: ChapterKeys,
        recorded: String?,
        identity: ChapterIdentity,
    ): String? = keys.keyOf(recorded, identity)

    /**
     * The downloaded chapter the chapter named by [identity] reads, among [downloads] of its work:
     * the one with its chapter key in the work of [keys] (a previous version of it included), else
     * the one with its source identity. For a chapter the list has, that one must not belong to
     * another chapter of the list; a chapter it does not have (one of the source the work had before a
     * migration) is read from its own download, whatever chapter that download belongs to now.
     */
    fun of(
        downloads: Collection<DownloadedChapter>,
        keys: ChapterKeys,
        identity: ChapterIdentity,
        libraryId: String? = null,
    ): DownloadedChapter? {
        val key = keys.keyOf(identity) ?: return downloads.firstOrNull { it.identity == identity }
        downloads.firstOrNull { it.chapterKey == key && (libraryId == null || it.libraryId == libraryId) }?.let { return it }
        return downloads.firstOrNull { download ->
            download.identity == identity && download.chapterKey.let { it == null || keys.versions(it).isEmpty() }
        }
    }

    /**
     * The place [chapter] occupies: its number in its work, or its key or identity without a number. A
     * work never has two downloaded chapters in one place.
     */
    fun place(chapter: DownloadedChapter): ChapterPlace {
        val libraryId = chapter.libraryId
        val number = chapter.chapterNumber
        val key = chapter.chapterKey
        return when {
            number != null && libraryId != null -> ChapterPlace.LibraryNumber(libraryId, number)
            number != null -> ChapterPlace.SourceNumber(MangaIdentity(chapter.sourceId, chapter.mangaId), number)
            key != null && libraryId != null -> ChapterPlace.Keyed(libraryId, key)
            else -> ChapterPlace.Identified(chapter.identity)
        }
    }

    /**
     * [download] as the list of its work ([keys]) sees it now: with the key of its chapter there and
     * that chapter's number. A download the list has neither by key nor by identity, such as one of
     * the source the work had before a migration, belongs to the listed chapter of its number
     * ([numbered]). Without any, it keeps the number it was recorded with and has no key.
     */
    fun aligned(
        download: DownloadedChapter,
        keys: ChapterKeys,
        numbered: Map<String, String>,
    ): DownloadedChapter {
        val key = keys.keyOf(download.chapterKey, download.identity) ?: download.chapterNumber?.let(numbered::get)
        val number = key?.let(keys::current)?.let { ChapterNumber.of(it.chapter)?.text }
        return download.copy(chapterKey = key, chapterNumber = number ?: download.chapterNumber)
    }

    /** The key of the current chapter of each canonical number of [chapters]: its latest variant. */
    fun numbered(chapters: List<LibraryChapter>): Map<String, String> {
        val current = chapters.filter { !it.superseded && it.key != null }
        val byId = current.associateBy { it.id }
        return ChapterVariantBusinessService
            .groups(current.map { it.chapter }, available = { byId.getValue(it.reference.id).availableAtSource })
            .mapNotNull { group ->
                ChapterNumber.of(group.latest)?.text?.let { it to checkNotNull(byId.getValue(group.latest.reference.id).key) }
            }.toMap()
    }

    /** Whether [a] and [b] would take the same [place]. */
    fun sameChapter(
        a: DownloadedChapter,
        b: DownloadedChapter,
    ): Boolean = place(a) == place(b)

    /**
     * The downloaded chapter [incoming] replaces among [existing]: the one in its place with another
     * id, or null when its place is free or already holds it.
     */
    fun replaced(
        existing: Collection<DownloadedChapter>,
        incoming: DownloadedChapter,
    ): DownloadedChapter? = existing.firstOrNull { it.id != incoming.id && sameChapter(it, incoming) }

    /** The one downloaded chapter of the canonical [number] of the library work [libraryId], whatever its version. */
    fun ofNumber(
        downloads: Collection<DownloadedChapter>,
        libraryId: String,
        number: String,
    ): DownloadedChapter? = downloads.firstOrNull { it.libraryId == libraryId && it.chapterNumber == number }

    /** Whether [download], read for the chapter named [identity], holds a previous version of it. */
    fun previousVersion(
        download: DownloadedChapter,
        identity: ChapterIdentity,
    ): Boolean = download.identity != identity

    /** Copies of one chapter, newest first: by completion, then admission, then sequence and id. */
    val NEWEST_FIRST: Comparator<DownloadCandidate> =
        compareByDescending<DownloadCandidate> { it.chapter.createdAt }
            .thenByDescending { it.admittedAt }
            .thenByDescending { it.sequence }
            .thenByDescending { it.chapter.id }

    /** [candidates] grouped by the [place] each belongs to, each group newest first. */
    fun groups(candidates: List<DownloadCandidate>): List<List<DownloadCandidate>> =
        candidates.groupBy { place(it.chapter) }.values.map { it.sortedWith(NEWEST_FIRST) }

    /**
     * The path of [candidate]'s output relative to the download folder, from its place in the output
     * layout: the last three components of the recorded path, split at `/` and `\`, must be
     * `library`, a work folder and the output of its id, with `.cbz` exactly for a CBZ. The rest of the
     * recorded path (the download folder of the time, whatever it contains) is ignored. Null for a
     * path outside that layout.
     */
    fun relativePath(candidate: DownloadCandidate): String? {
        val chapter = candidate.chapter
        val parts = candidate.outputPath.split('/', '\\').filter { it.isNotEmpty() }
        if (parts.size < 3) return null
        return OutputLayoutBusinessService
            .place(
                parts.takeLast(3).joinToString("/"),
                chapter.id,
                chapter.format == OutputFormat.CBZ,
            )?.relativePath
    }
}
