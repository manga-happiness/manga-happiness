package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.download.DownloadCandidate
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.library.ChapterKeys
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
     * the one with its source identity whose key the list does not have (none, or one of an earlier
     * list of the work, which counts as none).
     */
    fun of(
        downloads: Collection<DownloadedChapter>,
        keys: ChapterKeys,
        identity: ChapterIdentity,
        libraryId: String? = null,
    ): DownloadedChapter? {
        keys.keyOf(identity)?.let { key ->
            downloads
                .firstOrNull { it.chapterKey == key && (libraryId == null || it.libraryId == libraryId) }
                ?.let { return it }
        }
        return downloads.firstOrNull { download ->
            download.identity == identity && download.chapterKey.let { it == null || keys.versions(it).isEmpty() }
        }
    }

    /** Whether [a] and [b] would take the same place: the same key of a work, or the same identity without a key. */
    fun sameChapter(
        a: DownloadedChapter,
        b: DownloadedChapter,
    ): Boolean =
        if (a.chapterKey != null || b.chapterKey != null) {
            a.chapterKey == b.chapterKey && a.libraryId == b.libraryId
        } else {
            a.identity == b.identity
        }

    /**
     * The downloaded chapter [incoming] replaces among [existing]: the one in its place with another
     * id, or null when its place is free or already holds it.
     */
    fun replaced(
        existing: Collection<DownloadedChapter>,
        incoming: DownloadedChapter,
    ): DownloadedChapter? = existing.firstOrNull { it.id != incoming.id && sameChapter(it, incoming) }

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

    /**
     * [candidates] grouped by the chapter each belongs to (the same key of a work, or the same identity
     * without a key), each group newest first.
     */
    fun groups(candidates: List<DownloadCandidate>): List<List<DownloadCandidate>> =
        candidates
            .groupBy { candidate ->
                val chapter = candidate.chapter
                if (chapter.chapterKey !=
                    null
                ) {
                    listOf("key", chapter.libraryId, chapter.chapterKey)
                } else {
                    listOf("identity", chapter.identity)
                }
            }.values
            .map { it.sortedWith(NEWEST_FIRST) }

    /**
     * The path of [candidate]'s output relative to the download folder, from its place in the output
     * layout: the last three components of the recorded path, split at `/` and `\`, must be
     * `library`, the work folder `manga-…` and the output `chapter-…-<id>`, with `.cbz` exactly for a
     * CBZ. The rest of the recorded path (the download folder of the time, whatever it contains) is
     * ignored. Null for a path outside that layout.
     */
    fun relativePath(candidate: DownloadCandidate): String? {
        val chapter = candidate.chapter
        val parts = candidate.outputPath.split('/', '\\').filter { it.isNotEmpty() }
        if (parts.size < 3) return null
        val (library, work, output) = parts.takeLast(3)
        val suffix = if (chapter.format == OutputFormat.CBZ) "-${chapter.id}.cbz" else "-${chapter.id}"
        if (library != LIBRARY || !work.startsWith(WORK_PREFIX) || work.length == WORK_PREFIX.length ||
            !output.startsWith(OUTPUT_PREFIX) || !output.endsWith(suffix)
        ) {
            return null
        }
        if (chapter.format == OutputFormat.FOLDER && output.endsWith(".cbz")) return null
        return "$LIBRARY/$work/$output"
    }

    private const val LIBRARY = "library"
    private const val WORK_PREFIX = "manga-"
    private const val OUTPUT_PREFIX = "chapter-"
}
