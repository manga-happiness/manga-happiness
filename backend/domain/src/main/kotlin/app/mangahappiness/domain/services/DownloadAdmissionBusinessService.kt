package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.download.DownloadAdmissionPlan
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.download.QueueSnapshot

object DownloadAdmissionBusinessService {
    fun plan(
        snapshot: QueueSnapshot,
        limits: DownloadSettings,
        blockedSources: Set<String>,
        lastSource: String?,
        now: Long,
    ): DownloadAdmissionPlan? {
        val activePages =
            snapshot.pages.values
                .flatten()
                .filter { it.status in setOf(PageStatus.ADMITTED, PageStatus.DOWNLOADING) }
        val activeJobIds = activePages.mapTo(mutableSetOf()) { it.jobId }
        val activeSources =
            snapshot.jobs
                .filter { it.status == JobStatus.FETCHING_PAGES || it.id in activeJobIds }
                .mapTo(mutableSetOf()) { it.sourceId }
        if (activeSources.size > limits.maxSources) return null

        val currentChapters =
            snapshot.jobs
                .filter { it.status in setOf(JobStatus.FETCHING_PAGES, JobStatus.DOWNLOADING, JobStatus.WAITING_FOR_HUMAN) }
                .associateBy { it.sourceId }
        val candidates =
            snapshot.jobs
                .filter { it.status in setOf(JobStatus.QUEUED, JobStatus.DOWNLOADING) }
                .distinctBy { it.sourceId }
                .associateBy { it.sourceId }
        val orderedSources = rotate(candidates.keys.toList(), lastSource).filterNot { it in blockedSources }

        // Reserve slots for chapters with ready pages before admitting fresh metadata work.
        for (sourceId in orderedSources) {
            if (sourceId in activeSources || activeSources.size >= limits.maxSources) continue
            val job = currentChapters[sourceId] ?: candidates.getValue(sourceId)
            if (!chapterEligible(job, now)) continue
            val pages = snapshot.pages[job.id].orEmpty()
            if (pages.any { pageEligible(it, now) } || (pages.isNotEmpty() && pages.all { it.status == PageStatus.COMPLETE })) {
                activeSources += sourceId
            }
        }
        return DownloadAdmissionPlan(
            orderedSources,
            activeSources,
            currentChapters,
            candidates,
            (limits.maxPages - activePages.size).coerceAtLeast(0),
        )
    }

    /** Next admissions from the current state, then fair rounds assuming slots eventually free up. */
    fun presentationOrder(
        snapshot: QueueSnapshot,
        limits: DownloadSettings,
        blockedSources: Set<String>,
        lastSource: String?,
        now: Long,
    ): List<DownloadJob> {
        val waitingSources =
            snapshot.jobs
                .filter { it.status == JobStatus.WAITING_FOR_HUMAN }
                .map { it.sourceId }
                .toSet()
        val blocked = blockedSources + waitingSources
        val (running, pending) =
            snapshot.jobs.partition {
                it.status == JobStatus.PROCESSING ||
                    (
                        it.status in setOf(JobStatus.FETCHING_PAGES, JobStatus.DOWNLOADING) &&
                            it.sourceId !in blocked && it.nextAttemptAt <= now
                    )
            }
        val chapters = pending.filter { it.status == JobStatus.QUEUED }.groupBy { it.sourceId }
        val candidates = chapters.mapValues { (_, jobs) -> ArrayDeque(jobs) }
        val ordered = running.toMutableList()
        var cursor = lastSource
        plan(snapshot, limits, blocked, lastSource, now)?.let { first ->
            val active = first.activeSources.toMutableSet()
            for (source in first.orderedSources) {
                val job = first.currentChapters[source] ?: first.candidates.getValue(source)
                if (job.status != JobStatus.QUEUED || !chapterEligible(job, now) ||
                    !canUseSource(source, active, limits.maxSources)
                ) {
                    continue
                }
                ordered += job
                candidates.getValue(source).removeFirst()
                active += source
                cursor = source
            }
        }
        val sources = rotate(chapters.keys.toList(), cursor).filterNot { it in blocked }.toMutableList()
        while (sources.isNotEmpty()) {
            val turn = sources.iterator()
            while (turn.hasNext()) {
                val source = turn.next()
                val jobs = candidates.getValue(source)
                val job = jobs.firstOrNull()
                // The scheduler cannot skip the head of a source's queue during backoff.
                if (job == null || !chapterEligible(job, now)) {
                    turn.remove()
                } else {
                    ordered += jobs.removeFirst()
                }
            }
        }
        val placed = ordered.mapTo(hashSetOf()) { it.id }
        return ordered + pending.filterNot { it.id in placed }
    }

    private fun rotate(
        sources: List<String>,
        lastSource: String?,
    ): List<String> {
        val offset = sources.indexOf(lastSource) + 1
        return sources.drop(offset) + sources.take(offset)
    }

    fun canUseSource(
        sourceId: String,
        activeSources: Set<String>,
        maxSources: Int,
    ): Boolean = sourceId in activeSources || activeSources.size < maxSources

    fun chapterEligible(
        job: DownloadJob,
        now: Long,
    ): Boolean = job.status in setOf(JobStatus.QUEUED, JobStatus.DOWNLOADING) && job.nextAttemptAt <= now

    fun chapterTarget(
        job: DownloadJob,
        hasPages: Boolean,
    ): JobStatus = if (job.refreshPages || !hasPages) JobStatus.FETCHING_PAGES else JobStatus.DOWNLOADING

    fun pageEligible(
        page: DownloadPage,
        now: Long,
    ): Boolean = page.status == PageStatus.PENDING && page.nextAttemptAt <= now
}
