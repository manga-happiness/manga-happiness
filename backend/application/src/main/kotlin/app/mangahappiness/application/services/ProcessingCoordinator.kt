package app.mangahappiness.application.services

import app.mangahappiness.application.ChapterProcessor
import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.ChapterMetadata
import app.mangahappiness.application.models.ChapterOutput
import app.mangahappiness.application.models.WorkFolderPlacement
import app.mangahappiness.application.ports.DownloadProcessingActivity
import app.mangahappiness.application.ports.WorkFolderPlaces
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.services.DownloadBusinessService
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Processing has one worker, independent of network admission and bounded per image. */
class ProcessingCoordinator(
    private val queue: QueueStore,
    private val processor: ChapterProcessor,
    private val now: () -> Long = System::currentTimeMillis,
    private val worker: ExecutorService = Executors.newSingleThreadExecutor(),
    private val log: WorkLog = WorkLog.NONE,
    private val sourceLanguage: (String) -> String? = { null },
    private val folders: WorkFolderPlaces = WorkFolderPlaces.UNRECORDED,
) : AutoCloseable,
    DownloadProcessingActivity {
    private data class Active(
        val job: DownloadJob,
        val cancelled: AtomicBoolean,
        val future: Future<ChapterOutput>,
        val settlement: AtomicInteger,
        /** Keeps the work's folder from being renamed until the downloaded chapter is registered. */
        val placement: WorkFolderPlacement,
    )

    private var active: Active? = null
    private var closed = false

    /** Whether a job's output is being built (between its pick-up and its settlement). */
    @Synchronized
    override fun busy(): Boolean = active != null

    @Synchronized
    fun writers(sourceId: String): List<String> =
        active?.takeIf { it.job.sourceId == sourceId && it.settlement.get() != 2 }?.let { listOf(it.job.id) } ?: emptyList()

    @Synchronized
    fun stopWriters(jobIds: Set<String>): Boolean {
        val work = active?.takeIf { it.job.id in jobIds } ?: return true
        work.cancelled.set(true)
        work.settlement.compareAndSet(0, 2)
        work.future.cancel(true)
        return work.settlement.get() == 2
    }

    @Synchronized
    fun tick() {
        if (closed) return
        active?.let { work ->
            val current = queue.job(work.job.id)
            if (current?.status != JobStatus.PROCESSING || current.revision != work.job.revision) {
                work.cancelled.set(true)
                work.settlement.compareAndSet(0, 2)
                work.future.cancel(true)
                if (work.settlement.get() == 2) finish(work)
            } else if (work.future.isDone && work.settlement.get() == 2) {
                try {
                    val output = work.future.get()
                    // The downloaded chapter is registered with the completion, in the same transaction.
                    queue.complete(
                        DownloadBusinessService.transition(
                            current.copy(
                                sourcePageCount = output.sourcePageCount,
                                outputFileCount = output.outputFileCount,
                                warning = output.warning,
                                errorCode = null,
                            ),
                            if (output.warning == null) JobStatus.COMPLETED else JobStatus.COMPLETED_WITH_WARNING,
                            now(),
                        ),
                        output,
                    )
                } catch (error: Exception) {
                    val cause = error.cause ?: error
                    val code = if (cause is FileFailure) cause.code else "OUTPUT_FAILED"
                    queue.updateJob(DownloadBusinessService.transition(current.copy(errorCode = code), JobStatus.FAILED, now()))
                    log.within(mapOf("source" to current.sourceId, "job" to current.id)) { log.warn("Processing failed code=$code") }
                }
                finish(work)
            }
        }
        if (active == null) {
            val job = queue.unfinished().firstOrNull { it.status == JobStatus.PROCESSING } ?: return
            val cancelled = AtomicBoolean(false)
            val pages = queue.pages(job.id)
            val settlement = AtomicInteger(0)
            val placement = folders.place(job.libraryId, MangaIdentity(job.sourceId, job.mangaId), job.mangaTitle)
            val folder = placement.folder
            val future =
                worker.submit(
                    Callable {
                        if (!settlement.compareAndSet(0, 1)) throw java.util.concurrent.CancellationException()
                        try {
                            log.within(mapOf("source" to job.sourceId, "job" to job.id)) {
                                val metadata = ChapterMetadata.fromJob(job, sourceLanguage(job.sourceId)).copy(series = folder.series)
                                processor.process(job, pages, metadata, folder.name) {
                                    cancelled.get() ||
                                        Thread.currentThread().isInterrupted
                                }
                            }
                        } finally {
                            settlement.set(2)
                        }
                    },
                )
            active = Active(job, cancelled, future, settlement, placement)
        }
    }

    private fun finish(work: Active) {
        active = null
        work.placement.close()
    }

    @Synchronized
    override fun close() {
        closed = true
        active?.let {
            it.cancelled.set(true)
            it.settlement.compareAndSet(0, 2)
            it.future.cancel(true)
        }
        worker.shutdownNow()
        worker.awaitTermination(5, TimeUnit.SECONDS)
    }
}
