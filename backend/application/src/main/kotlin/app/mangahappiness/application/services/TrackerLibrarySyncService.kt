package app.mangahappiness.application.services

import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.DueLibrarySync
import app.mangahappiness.application.models.TrackerSyncReason
import app.mangahappiness.application.models.TrackerSyncResult
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.TrackerLinkStore
import app.mangahappiness.domain.models.tracker.TrackerRuleViolation
import app.mangahappiness.domain.models.tracker.TrackerWorkKey
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The periodic library synchronization of each tracker connection that turned it on (every 12 or
 * 24 hours): every work of the owner's personal library linked through that connection is
 * synchronized both ways, as opening it does, so the higher counter always wins and nothing is ever
 * lowered. Runs never overlap and go in their own thread, one connection and one work at a time,
 * spaced by [paceMillis]. A run is recorded when it starts, so a failure or a restart waits for the
 * next period instead of repeating. A rate limit waits once for the provider; any other provider
 * failure (expired access, outage) ends that connection's run, while one work the provider refuses
 * never stops the others. Only linked works take part: synchronization never creates a link. The
 * run logs when it starts and ends, and so does each connection, with its user and its counts.
 */
class TrackerLibrarySyncService(
    private val trackers: TrackerService,
    private val links: TrackerLinkStore,
    private val sync: TrackerSyncService,
    private val library: LibraryRepository,
    private val personal: PersonalLibraryStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val pause: (Long) -> Unit = Thread::sleep,
    private val paceMillis: Long = 1_500,
    private val maxWaitMillis: Long = 300_000,
    private val log: WorkLog = WorkLog.NONE,
    /** Runs a started run; production uses the service's own thread, tests may run it in place. */
    executor: ExecutorService? = null,
) : AutoCloseable {
    private val runner: ExecutorService =
        executor ?: Executors.newSingleThreadExecutor { Thread(it, "manga-tracker-library-sync").apply { isDaemon = true } }

    @Volatile private var running = false

    @Volatile private var closed = false

    /** Starts a run with the connections due now, unless one is running. */
    @Synchronized
    fun tick() {
        if (closed || running) return
        val due = trackers.dueLibrarySyncs(now())
        if (due.isEmpty()) return
        running = true
        runner.submit {
            val started = now()
            var finished = 0
            runCatching { log.info("Tracker library synchronization started connections=${due.size}") }
            try {
                for (connection in due) {
                    if (closed) break
                    try {
                        synchronize(connection)
                    } catch (failure: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    } catch (failure: RuntimeException) {
                        // One connection failing never stops the others; it waits for its next period.
                        runCatching {
                            log.warn(
                                "Tracker library synchronization of a connection failed connection=${connection.connectionId} " +
                                    "${sync.who(connection.userId)} error=${failure.javaClass.simpleName}",
                            )
                        }
                    }
                    finished++
                }
            } finally {
                running = false
                runCatching {
                    log.info(
                        "Tracker library synchronization finished connections=${due.size} completed=$finished " +
                            "durationMs=${now() - started}" + if (closed) " stopped=shutdown" else "",
                    )
                }
            }
        }
    }

    private fun synchronize(due: DueLibrarySync) {
        trackers.markLibrarySynced(due.connectionId, now())
        val account = trackers.stored(due.userId, due.connectionId).info
        val who = sync.who(due.userId)
        val linked =
            links.libraryLinks(due.userId, due.connectionId).mapNotNull { link ->
                val libraryId = (link.work as? TrackerWorkKey.Library)?.libraryId ?: return@mapNotNull null
                if (!personal.contains(due.userId, libraryId)) return@mapNotNull null
                library.entryById(libraryId)?.identity?.let { link to it }
            }
        log.info(
            "Tracker library synchronization of a connection started provider=${account.provider} connection=${account.id} " +
                "$who works=${linked.size}",
        )
        val outcomes = mutableMapOf<String, Int>()
        var stopped: String? = null
        for ((index, entry) in linked.withIndex()) {
            if (closed) {
                stopped = "shutdown"
                break
            }
            if (index > 0) pause(paceMillis)
            val (link, work) = entry
            val outcome = step(due.userId, work.sourceId, work.mangaId, TrackerSyncService.LinkedWork(link, account))
            outcomes.merge(outcome.outcome, 1, Int::plus)
            if (outcome.stop) {
                stopped = outcome.error ?: "stopped"
                break
            }
        }
        log.info(
            "Tracker library synchronization of a connection finished provider=${account.provider} connection=${account.id} " +
                "$who works=${linked.size} sent=${outcomes[TrackerSyncResult.SENT] ?: 0} " +
                "imported=${outcomes[TrackerSyncResult.IMPORTED] ?: 0} unchanged=${outcomes[TrackerSyncResult.UNCHANGED] ?: 0} " +
                "ambiguous=${outcomes[TrackerSyncResult.AMBIGUOUS] ?: 0} failed=${outcomes[TrackerSyncResult.FAILED] ?: 0}" +
                (stopped?.let { " stopped=$it" } ?: ""),
        )
    }

    /** What one work's step did, and whether it ends the connection's run. */
    private class Step(
        val outcome: String,
        val stop: Boolean = false,
        val error: String? = null,
    )

    private fun step(
        userId: String,
        sourceId: String,
        mangaId: String,
        item: TrackerSyncService.LinkedWork,
    ): Step {
        var waited = false
        while (true) {
            try {
                return Step(sync.synchronizeLinked(userId, sourceId, mangaId, item, TrackerSyncReason.AUTOMATIC_SYNC).outcome)
            } catch (failure: TrackerFailure) {
                if (failure.code == TrackerFailure.REJECTED) return Step(TrackerSyncResult.FAILED, error = failure.code)
                if (failure.code != TrackerFailure.RATE_LIMITED || waited || closed) {
                    return Step(TrackerSyncResult.FAILED, stop = true, error = failure.code)
                }
                waited = true
                pause(((failure.retryAfterSeconds ?: DEFAULT_WAIT_SECONDS) * 1000).coerceIn(0, maxWaitMillis))
            } catch (failure: TrackerRuleViolation) {
                return Step(
                    TrackerSyncResult.FAILED,
                    stop = failure.code == TrackerRuleViolation.CONNECTION_NOT_FOUND,
                    error = failure.code,
                )
            }
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        runner.shutdownNow()
        runner.awaitTermination(5, TimeUnit.SECONDS)
    }

    private companion object {
        const val DEFAULT_WAIT_SECONDS = 60L
    }
}
