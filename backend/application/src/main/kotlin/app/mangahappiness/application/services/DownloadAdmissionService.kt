package app.mangahappiness.application.services

import app.mangahappiness.application.models.Admissions
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.download.QueueSnapshot
import app.mangahappiness.domain.services.DownloadAdmissionBusinessService
import app.mangahappiness.domain.services.DownloadBusinessService
import java.util.UUID

/** One coordinator per business database. A returned admission is already durable. */
class DownloadAdmissionService(
    private val queue: QueueStore,
    private val settings: SettingsStore,
    private val owner: String,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val leaseMillis: Long = 120_000,
) {
    @Volatile private var lastSource: String? = null

    fun presentationOrder(
        snapshot: QueueSnapshot,
        blockedSources: Set<String>,
    ): List<DownloadJob> =
        DownloadAdmissionBusinessService.presentationOrder(snapshot, settings.settings(), blockedSources, lastSource, now())

    @Synchronized
    fun admit(blockedSources: Set<String> = emptySet()): Admissions {
        val snapshot = queue.snapshot()
        val limits = settings.settings()
        val plan =
            DownloadAdmissionBusinessService.plan(snapshot, limits, blockedSources, lastSource, now())
                ?: return Admissions(emptyList(), emptyList())
        val activeSources = plan.activeSources.toMutableSet()
        val chaptersBySource = plan.currentChapters.toMutableMap()
        val admittedChapters = mutableListOf<DownloadJob>()
        val admittedPages = mutableListOf<DownloadPage>()
        val existingOperations = mutableSetOf<String>()
        var pageBudget = plan.pageBudget
        for (sourceId in plan.orderedSources) {
            if (!DownloadAdmissionBusinessService.canUseSource(sourceId, activeSources, limits.maxSources)) continue
            val job = chaptersBySource[sourceId] ?: plan.candidates.getValue(sourceId)
            if (!DownloadAdmissionBusinessService.chapterEligible(job, now())) continue
            if (job.status == JobStatus.QUEUED) {
                val target = DownloadAdmissionBusinessService.chapterTarget(job, !snapshot.pages[job.id].isNullOrEmpty())
                val changed =
                    DownloadBusinessService.transition(job, target, now()).copy(
                        operationId =
                            if (target ==
                                JobStatus.FETCHING_PAGES
                            ) {
                                newId()
                            } else {
                                null
                            },
                    )
                if (!queue.updateJob(changed)) continue
                val persisted = changed.copy(revision = job.revision + 1)
                admittedChapters += persisted
                chaptersBySource[sourceId] = persisted
                activeSources += sourceId
                lastSource = sourceId
            } else {
                chaptersBySource[sourceId] = job
            }
        }
        // One page per source in each round keeps a long chapter from monopolizing the budget.
        var progress = true
        while (pageBudget > 0 && progress) {
            progress = false
            for (sourceId in plan.orderedSources) {
                if (pageBudget == 0) break
                if (!DownloadAdmissionBusinessService.canUseSource(sourceId, activeSources, limits.maxSources)) continue
                val job = chaptersBySource[sourceId] ?: continue
                if (job.status != JobStatus.DOWNLOADING) continue
                val page =
                    snapshot.pages[job.id].orEmpty().firstOrNull {
                        DownloadAdmissionBusinessService.pageEligible(it, now()) &&
                            admittedPages.none { admitted -> admitted.jobId == it.jobId && admitted.id == it.id }
                    } ?: continue
                val admitted =
                    page.copy(
                        status = PageStatus.ADMITTED,
                        operationId = page.operationId ?: newId(),
                        leaseOwner = owner,
                        leaseExpiresAt =
                            now() + leaseMillis,
                    )
                if (!queue.admitPage(admitted, job.revision)) continue
                page.operationId?.let(existingOperations::add)
                admittedPages += admitted
                activeSources += sourceId
                lastSource = sourceId
                pageBudget--
                progress = true
            }
        }
        return Admissions(admittedChapters, admittedPages, existingOperations)
    }
}
