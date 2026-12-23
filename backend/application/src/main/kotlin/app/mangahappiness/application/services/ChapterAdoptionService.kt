package app.mangahappiness.application.services

import app.mangahappiness.application.ChapterOutputAdoption
import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.AdoptionOutcome
import app.mangahappiness.application.models.ChapterMetadata
import app.mangahappiness.application.models.StagedImportItem
import app.mangahappiness.application.ports.DownloadedChapterGuard
import app.mangahappiness.application.ports.WorkFolderPlaces
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.download.WorkFolder
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.services.ChapterKeyBusinessService
import app.mangahappiness.domain.services.DownloadedChapterBusinessService
import java.io.IOException
import java.io.UncheckedIOException

/**
 * The single pipeline from an import item, already identified as a chapter of a library work, to a
 * downloaded chapter of origin `IMPORTED` with a verified output; no download job is created. The
 * output is promoted before it is registered, so a downloaded chapter never points at a missing
 * output, and one that could not be registered is deleted. Registering replaces the downloaded
 * chapter of the same chapter, whose output is then recorded for removal and deleted after the
 * commit.
 *
 * The registration and the replacements run holding the [DownloadedChapterGuard] of every
 * downloaded chapter they may replace and of the new one, so a rewrite of a replaced output (an
 * image conversion) either swaps before (its result is then deleted with the replaced output) or
 * finds its chapter replaced and discards its result. Deleting an unregistered output holds the
 * guard of its id too. The output goes to the folder of its work, which is not renamed until the
 * downloaded chapter is registered.
 */
class ChapterAdoptionService(
    private val downloads: DownloadedChapterStore,
    private val settings: SettingsStore,
    private val adoption: ChapterOutputAdoption,
    private val reader: ChapterOutputReader,
    private val guard: DownloadedChapterGuard,
    private val now: () -> Long = System::currentTimeMillis,
    private val sourceLanguage: (String) -> String? = { null },
    private val folders: WorkFolderPlaces = WorkFolderPlaces.UNRECORDED,
) {
    /**
     * Adopts [item] of session [sessionId] as [chapter] of [entry] under [downloadId]. Without
     * [replace], a chapter that already has a valid download, or another chapter of the work with
     * the same canonical number that has one, is skipped with `ALREADY_DOWNLOADED`; a download of the
     * chapter that no longer validates is replaced. With it, those downloads are replaced, only after
     * the new output was promoted and registered. A local [chapter] the work does not list yet is
     * added to its list in the transaction that registers the downloaded chapter.
     */
    fun adopt(
        entry: LibraryEntry,
        chapter: LibraryChapter,
        sessionId: String,
        item: StagedImportItem,
        downloadId: String,
        replace: Boolean,
    ): AdoptionOutcome {
        val number = ChapterNumber.of(chapter.chapter)
        val previous = sameChapter(entry, chapter, number)
        if (!replace && previous.any { reader.images(it) != null }) return AdoptionOutcome.Skipped(ALREADY_DOWNLOADED)
        val manga = entry.snapshot.details.manga
        val source = MangaIdentity(chapter.chapter.reference.sourceId, chapter.chapter.mangaId)
        return folders.place(entry.libraryId, source, manga.title).use { placement ->
            adopt(entry, chapter, sessionId, item, downloadId, replace, number, previous, placement.folder)
        }
    }

    private fun adopt(
        entry: LibraryEntry,
        chapter: LibraryChapter,
        sessionId: String,
        item: StagedImportItem,
        downloadId: String,
        replace: Boolean,
        number: ChapterNumber?,
        previous: List<DownloadedChapter>,
        folder: WorkFolder,
    ): AdoptionOutcome {
        val time = now()
        // The adoption processes the files like a download of this chapter; this job is never stored.
        val processing =
            DownloadJob(
                id = downloadId,
                sourceId = chapter.chapter.reference.sourceId,
                mangaId = chapter.chapter.mangaId,
                chapterId = chapter.id,
                mangaTitle = folder.series,
                chapterName = chapter.chapter.name,
                chapterReference = chapter.chapter.reference,
                options = settings.settings().outputOptions(),
                status = JobStatus.PROCESSING,
                createdAt = time,
                updatedAt = time,
                mangaSnapshot = entry.snapshot.details.manga,
                libraryId = entry.libraryId,
                chapterNumber = number?.text,
                chapterKey = chapter.key,
            )
        val adopted =
            try {
                val metadata = ChapterMetadata.fromJob(processing, sourceLanguage(processing.sourceId))
                adoption.adopt(processing, sessionId, item, metadata, folder.name)
            } catch (failure: FileFailure) {
                return AdoptionOutcome.Failed(failure.code)
            } catch (_: IOException) {
                return AdoptionOutcome.Failed(OUTPUT_FAILED)
            } catch (_: UncheckedIOException) {
                return AdoptionOutcome.Failed(OUTPUT_FAILED)
            }
        val output = adopted.output
        return guard.locked(previous.map { it.id } + downloadId) {
            val registration =
                try {
                    downloads.register(
                        DownloadedChapter(
                            id = downloadId,
                            libraryId = entry.libraryId,
                            chapterKey = chapter.key,
                            sourceId = processing.sourceId,
                            mangaId = processing.mangaId,
                            chapterId = processing.chapterId,
                            chapterNumber = processing.chapterNumber,
                            mangaTitle = processing.mangaTitle,
                            chapterName = processing.chapterName,
                            relativePath = output.path,
                            format = OutputFormat.of(processing.options.saveAsCbz),
                            fileCount = output.outputFileCount,
                            bytes = output.bytes,
                            origin = DownloadOrigin.IMPORTED,
                            createdAt = now(),
                        ),
                        chapter.takeIf { it.local && entry.chapter(it.id) == null },
                    )
                } catch (_: RuntimeException) {
                    runCatching { adoption.discardUnregistered(downloadId) }
                    return@locked AdoptionOutcome.Failed(RECORD_FAILED)
                }
            val replaced = registration.replaced.mapTo(mutableListOf()) { it.id }
            if (replace) {
                for (old in previous) {
                    if (old.id in replaced || old.id == downloadId) continue
                    if (downloads.discard(old.id, REPLACED)) replaced += old.id
                }
            }
            AdoptionOutcome.Imported(registration.chapter, replaced)
        }
    }

    /**
     * Settles an adoption interrupted under [downloadId]: its downloaded chapter when the adoption
     * finished, otherwise null after deleting what it had promoted or staged without a record. An
     * output with a downloaded chapter is never deleted here.
     */
    fun reconcile(downloadId: String): DownloadedChapter? =
        guard.locked(downloadId) {
            downloads.downloaded(downloadId) ?: run {
                adoption.discardUnregistered(downloadId)
                null
            }
        }

    /**
     * The downloaded chapters of [chapter] (by its chapter key, any version included) and of the
     * other chapters of [entry] with the same canonical [number].
     */
    fun sameChapter(
        entry: LibraryEntry,
        chapter: LibraryChapter,
        number: ChapterNumber? = ChapterNumber.of(chapter.chapter),
    ): List<DownloadedChapter> {
        val keys = ChapterKeyBusinessService.keys(entry.chapters)
        val binding = entry.binding
        val work =
            downloads.ofWork(
                entry.libraryId,
                binding?.sourceId ?: chapter.chapter.reference.sourceId,
                binding?.mangaId ?: chapter.chapter.mangaId,
            )
        val identity = ChapterIdentity(chapter.chapter.reference.sourceId, chapter.chapter.mangaId, chapter.id)
        val own = listOfNotNull(DownloadedChapterBusinessService.of(work, keys, identity, entry.libraryId))
        val sameNumber = work.filter { it.chapterId == chapter.id || (number != null && it.chapterNumber == number.text) }
        return (own + sameNumber).distinctBy { it.id }
    }

    companion object {
        const val ALREADY_DOWNLOADED = "ALREADY_DOWNLOADED"
        const val OUTPUT_FAILED = "OUTPUT_FAILED"
        const val RECORD_FAILED = "RECORD_FAILED"
        private const val REPLACED = "REPLACED"
    }
}
