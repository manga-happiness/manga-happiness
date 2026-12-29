package app.mangahappiness.application.services

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.models.AutomaticSourceUpdates
import app.mangahappiness.application.stores.RepositoryRefreshStore
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshOrigin
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshRun
import app.mangahappiness.domain.models.source.repository.RepositoryRefreshSettings
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Scheduled and manual refreshes of every registered repository index, so new sources and
 * versions appear without opening the repositories page. A run never overlaps another and runs in
 * its own thread. A scheduled run records its start before reading any index, so a restart does not
 * repeat it.
 *
 * Unless the administrator turned that off, a scheduled run also starts the [updates] of the installed
 * sources the indexes offer, and the sources it left waiting for their downloads are looked at again
 * at each tick. A manual refresh, which opening the sources page also starts, never updates a source,
 * and no run ever installs one.
 */
class RepositoryRefreshCoordinator(
    private val store: RepositoryRefreshStore,
    private val repositories: SourceRepositoryService,
    private val updates: () -> AutomaticSourceUpdates = { AutomaticSourceUpdates(0, false) },
    private val now: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    private val runner: ExecutorService =
        Executors.newSingleThreadExecutor { Thread(it, "manga-repository-refresh").apply { isDaemon = true } }

    @Volatile private var current: RepositoryRefreshRun? = null

    @Volatile private var closed = false

    fun settings(): RepositoryRefreshSettings = store.settings()

    fun saveSettings(value: RepositoryRefreshSettings): RepositoryRefreshSettings = store.saveSettings(value)

    /** When the next scheduled run starts, or null while the schedule is off. */
    fun nextScheduledAt(): Long? {
        val hours = store.settings().intervalHours ?: return null
        val last = store.lastScheduledAt() ?: return now()
        return last + hours * HOUR
    }

    /** Whether some source still waits for its downloads to end before its automatic update. */
    fun updatesWaiting(): Boolean = current == null && store.updatesPending()

    fun running(): RepositoryRefreshRun? = current

    fun latest(): RepositoryRefreshRun? = store.latest()

    /** Starts the scheduled run when it is due, else the source updates that were waiting. */
    @Synchronized
    fun tick() {
        if (closed || current != null) return
        val next = nextScheduledAt() ?: return
        if (now() >= next) {
            val updating = store.settings().automaticUpdates
            store.markScheduled(now(), updating)
            start(RepositoryRefreshOrigin.SCHEDULED, updating)
        } else if (store.updatesPending()) {
            startUpdates()
        }
    }

    /** Starts a refresh of every repository now, outside the schedule. */
    @Synchronized
    fun startManual(): RepositoryRefreshRun {
        if (closed || current != null) throw AutomationFailure(AutomationFailure.REFRESH_ALREADY_RUNNING)
        return start(RepositoryRefreshOrigin.MANUAL)
    }

    private fun start(
        origin: RepositoryRefreshOrigin,
        updating: Boolean = false,
    ): RepositoryRefreshRun {
        val run = RepositoryRefreshRun(origin, now())
        current = run
        runner.submit { execute(run, updating) }
        return run
    }

    /** Starts the updates the catalog offers and returns how many, unless they were turned off meanwhile. */
    private fun startUpdates(): Int {
        if (!store.settings().automaticUpdates) return 0
        val result = updates()
        store.saveUpdatesPending(result.waiting)
        return result.started
    }

    private fun execute(
        run: RepositoryRefreshRun,
        updating: Boolean,
    ) {
        val finished =
            try {
                val results = repositories.refreshAll()
                val failed = results.count { it.errorCode != null }
                run.copy(
                    finishedAt = now(),
                    refreshed = results.size - failed,
                    failed = failed,
                    updatesAvailable = repositories.offers().count { it.source.newerThanInstalled },
                    updatesStarted = if (updating) startUpdates() else 0,
                )
            } catch (_: RuntimeException) {
                run.copy(finishedAt = now(), failed = runCatching { repositories.repositories().size }.getOrDefault(0))
            }
        try {
            store.saveLatest(finished)
        } finally {
            current = null
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        runner.shutdownNow()
        runner.awaitTermination(5, TimeUnit.SECONDS)
    }

    private companion object {
        const val HOUR = 3_600_000L
    }
}
