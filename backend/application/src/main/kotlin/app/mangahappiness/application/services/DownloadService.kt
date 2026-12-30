package app.mangahappiness.application.services

import app.mangahappiness.application.QueueFailure
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.QueueSnapshot
import app.mangahappiness.domain.models.library.LibraryAdmission
import app.mangahappiness.domain.services.DownloadBusinessService
import app.mangahappiness.domain.services.DownloadRetryBusinessService
import java.util.UUID

/** Submission never invokes a source. The scheduler can only observe committed admissions. */
class DownloadService(
    private val queue: QueueStore,
    private val settings: SettingsStore,
    private val catalog: SelectionService,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val retrySource: (String) -> Unit = {},
) {
    fun submit(
        manga: Manga,
        chapters: List<Chapter>,
        sourceRevision: String? = null,
        libraryAdmission: LibraryAdmission? = null,
        origin: JobOrigin = JobOrigin.MANUAL,
        discoveryId: String? = null,
    ): List<DownloadJob> = jobs(manga, chapters, sourceRevision, origin, discoveryId).map { queue.submit(it, libraryAdmission) }

    fun submitReadahead(
        manga: Manga,
        chapters: List<Chapter>,
        sourceRevision: String?,
        libraryAdmission: LibraryAdmission,
    ): List<DownloadJob> = queue.admitReadahead(jobs(manga, chapters, sourceRevision, JobOrigin.READAHEAD, null), libraryAdmission)

    private fun jobs(
        manga: Manga,
        chapters: List<Chapter>,
        sourceRevision: String?,
        origin: JobOrigin,
        discoveryId: String?,
    ): List<DownloadJob> {
        val selected = DownloadBusinessService.chaptersForDownload(manga, chapters)
        val options = settings.settings().outputOptions()
        return selected.map { chapter ->
            val time = now()
            DownloadJob(
                id = newId(),
                sourceId = manga.reference.sourceId,
                mangaId = manga.reference.id,
                chapterId = chapter.reference.id,
                mangaTitle = manga.title,
                chapterName = chapter.name,
                chapterReference = chapter.reference,
                options = options,
                createdAt = time,
                updatedAt = time,
                mangaSnapshot = manga,
                sourceRevision = sourceRevision,
                chapterNumber =
                    (chapter.canonicalNumber ?: ChapterNumber.recognize(chapter.number, chapter.name, manga.recognizedTitle))?.text,
                origin = origin,
                discoveryId = discoveryId,
            )
        }
    }

    fun snapshot(): QueueSnapshot = queue.snapshot()

    fun submitLibrary(
        libraryId: String,
        expectedBindingRevision: Long,
        chapterIds: List<String>,
    ): List<DownloadJob> {
        val selection = catalog.librarySelection(libraryId, expectedBindingRevision, chapterIds)
        return submit(selection.manga, selection.chapters, selection.sourceRevision, LibraryAdmission(libraryId, expectedBindingRevision))
    }

    fun submit(
        sourceId: String,
        mangaId: String,
        chapterIds: List<String>,
    ): List<DownloadJob> {
        val selection = catalog.selection(sourceId, mangaId, chapterIds)
        return submit(selection.manga, selection.chapters, selection.sourceRevision)
    }

    fun job(id: String): DownloadJob = queue.job(id) ?: throw QueueFailure("JOB_NOT_FOUND")

    fun pause(id: String): DownloadJob = change(id, JobStatus.PAUSED)

    fun resume(id: String): DownloadJob {
        val job = job(id)
        if (job.status != JobStatus.PAUSED) throw QueueFailure("INVALID_STATE")
        retrySource(job.sourceId)
        return save(DownloadBusinessService.resume(job, now()))
    }

    fun cancel(id: String): DownloadJob = change(id, JobStatus.CANCELLED)

    fun changeAll(action: String): Int {
        val target =
            when (action) {
                "pause" -> JobStatus.PAUSED
                "resume" -> JobStatus.QUEUED
                "cancel" -> JobStatus.CANCELLED
                else -> throw QueueFailure("UNKNOWN_ACTION")
            }
        val changed = queue.changeUnfinished(target, now())
        if (target == JobStatus.QUEUED) {
            for (source in changed.map { it.sourceId }.distinct()) {
                try {
                    retrySource(source)
                } catch (_: app.mangahappiness.application.SourceFailure) {
                    // The durable job stays queued if its source cannot be reached yet.
                }
            }
        }
        return changed.size
    }

    /** Tries a failed job again, or a job that waits for its site before the time the site gave. */
    fun retry(id: String): DownloadJob {
        val job = job(id)
        val waiting = job.status == JobStatus.QUEUED && DownloadRetryBusinessService.waitsForSite(job, now())
        if (job.status != JobStatus.FAILED && !waiting) throw QueueFailure("INVALID_STATE")
        if (DownloadBusinessService.hasActiveDuplicate(job, queue.jobs())) throw QueueFailure("CHAPTER_ALREADY_ACTIVE")
        retrySource(job.sourceId)
        val retried = DownloadBusinessService.retry(job, now())
        if (!queue.retryJob(retried)) throw QueueFailure("STALE_JOB")
        return retried.copy(revision = job.revision + 1)
    }

    /**
     * Downloads the chapter of failed or cancelled job [id] again: a new job, admitted from the
     * identity and catalog data the job recorded with the current output options, takes its place in
     * one transaction, without the transient catalog. An active job of the chapter is returned and
     * nothing is deleted.
     */
    fun redo(id: String): DownloadJob {
        val job = job(id)
        if (job.status != JobStatus.FAILED && job.status != JobStatus.CANCELLED) throw QueueFailure("INVALID_STATE")
        retrySource(job.sourceId)
        val time = now()
        val replacement =
            DownloadJob(
                id = newId(),
                sourceId = job.sourceId,
                mangaId = job.mangaId,
                chapterId = job.chapterId,
                mangaTitle = job.mangaTitle,
                chapterName = job.chapterName,
                chapterReference = job.chapterReference,
                options = settings.settings().outputOptions(),
                createdAt = time,
                updatedAt = time,
                mangaSnapshot = job.mangaSnapshot,
                sourceRevision = job.sourceRevision,
                chapterNumber = job.chapterNumber,
                origin = job.origin,
                discoveryId = job.discoveryId,
                chapterKey = job.chapterKey,
            )
        return queue.redo(job, replacement)
    }

    /** Deletes finished job [id] from the history; its downloaded chapter stays. */
    fun delete(id: String) = queue.deleteJob(id)

    /** Deletes every finished job from the history; unfinished jobs stay. */
    fun clearHistory(): Int = queue.clearHistory()

    private fun change(
        id: String,
        target: JobStatus,
    ): DownloadJob {
        val job = job(id)
        val changed =
            try {
                DownloadBusinessService.transition(job, target, now())
            } catch (_: IllegalArgumentException) {
                throw QueueFailure("INVALID_STATE")
            }
        return if (job.status == target) job else save(changed)
    }

    private fun save(job: DownloadJob): DownloadJob {
        if (!queue.updateJob(job)) throw QueueFailure("STALE_JOB")
        return job.copy(revision = job.revision + 1)
    }
}
