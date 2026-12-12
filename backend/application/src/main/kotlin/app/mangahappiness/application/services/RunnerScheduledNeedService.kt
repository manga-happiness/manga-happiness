package app.mangahappiness.application.services

import app.mangahappiness.application.RunnerScheduledNeeds
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus

/**
 * The next scheduled need of the runner, from the existing schedules: the next chapter check round
 * and the earliest pending download retry. Paused and terminal work never counts.
 */
class RunnerScheduledNeedService(
    private val queue: QueueStore,
    private val nextChapterCheck: () -> Long?,
    private val now: () -> Long = System::currentTimeMillis,
) : RunnerScheduledNeeds {
    override fun nextNeedAt(): Long? {
        val time = now()
        val jobs = queue.jobs().filter { !it.status.terminal && it.status != JobStatus.PAUSED }
        val retries =
            jobs.map { it.nextAttemptAt } +
                jobs.flatMap { job ->
                    queue
                        .pages(job.id)
                        .filter { it.status in setOf(PageStatus.PENDING, PageStatus.FAILED) }
                        .map { it.nextAttemptAt }
                }
        val retry = retries.filter { it > time }.minOrNull()
        val check = runCatching { nextChapterCheck() }.getOrNull()
        return listOfNotNull(retry, check).minOrNull()
    }
}
