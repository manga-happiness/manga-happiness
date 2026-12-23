package app.mangahappiness.application.stores

import app.mangahappiness.application.models.DownloadRegistration
import app.mangahappiness.application.models.DownloadedWorks
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.library.LibraryChapter

/**
 * Downloaded chapters: the only record linking a chapter to its final files. A work has at most one
 * per chapter key and one per source identity among those without a key, which the database
 * enforces. Every write is one short transaction; an output that loses its record is recorded for
 * removal in that same transaction, never deleted inside it.
 */
interface DownloadedChapterStore {
    fun downloaded(id: String): DownloadedChapter?

    fun all(): List<DownloadedChapter>

    /**
     * The downloaded chapters that can belong to the library work [libraryId], newest first: those
     * linked to it and every one without a link. A link always names a present work (the database
     * refuses to delete a linked one), so a record linked to another work never belongs to this one.
     */
    fun linkedOrUnlinked(libraryId: String): List<DownloadedChapter>

    /**
     * The downloaded chapters of a work: those linked to [libraryId] and those of its source work
     * [sourceId]/[mangaId] without a link, newest first.
     */
    fun ofWork(
        libraryId: String?,
        sourceId: String?,
        mangaId: String?,
    ): List<DownloadedChapter>

    /**
     * The works with downloaded chapters, read from the records in one transaction without touching
     * their files: the distinct library links, and the distinct source works of unlinked records.
     */
    fun downloadedWorks(): DownloadedWorks

    /** Which of [ids] have a downloaded chapter. */
    fun present(ids: Collection<String>): Set<String>

    /**
     * Registers [chapter] with the effective key its work's list gives it (its key is recomputed;
     * [DownloadedChapter.chapterKey] only says which one it was recorded with) and with the library
     * link of its work when it has one. The downloaded chapter in its place under another id is
     * replaced, and its output recorded for removal. Registering the same id again updates it.
     * With [local], the import's local chapter is added to the work's list in the same transaction,
     * so the downloaded chapter takes its key; it fails when the work is gone.
     */
    fun register(
        chapter: DownloadedChapter,
        local: LibraryChapter? = null,
    ): DownloadRegistration

    /**
     * Deletes the downloaded chapter [id] while it still records [relativePath], after its files
     * were deleted. False when it is gone or changed. The local chapter of its work it was the only
     * copy of (one with its key that no source chapter replaced) is removed from the list with it.
     */
    fun delete(
        id: String,
        relativePath: String,
    ): Boolean

    /** Deletes the downloaded chapter [id] and records its output for removal; false when it is unknown. */
    fun discard(
        id: String,
        reason: String,
    ): Boolean

    /** Records the measured size of [id]'s output. */
    fun measured(
        id: String,
        bytes: Long,
    )

    /**
     * Records that the output of [id] moved from [fromPath] to [toPath], the same output in another
     * work folder. False, changing nothing, when it is gone or records another path.
     */
    fun moved(
        id: String,
        fromPath: String,
        toPath: String,
    ): Boolean

    /**
     * Records that the output of [id] at [relativePath], now of [bytes], carries the work name [series].
     * False, changing nothing, when it is gone or records another path.
     */
    fun retitled(
        id: String,
        relativePath: String,
        series: String,
        bytes: Long,
    ): Boolean

    /**
     * Moves the downloaded chapter [id] to its output in the other container: one conditional update
     * of its path to [toPath], its format to [format] and its size to [bytes], applied only while it
     * still records [fromPath] in the other format. Returns whether it was moved; false (never an
     * exception) when it is gone, records another path or format, or another downloaded chapter
     * already records [toPath]. Nothing else of the downloaded chapter changes.
     */
    fun relocated(
        id: String,
        fromPath: String,
        toPath: String,
        format: OutputFormat,
        bytes: Long,
    ): Boolean
}
