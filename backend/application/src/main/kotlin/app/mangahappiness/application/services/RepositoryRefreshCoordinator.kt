package app.mangahappiness.application.services

import app.mangahappiness.application.AutomationFailure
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
 * its own thread; it never installs or updates a source. A scheduled run records its start before
 * reading any index, so a restart does not repeat it.
 */
class RepositoryRefreshCoordinator(
    private val store: RepositoryRefreshStore,
    private val repositories: SourceRepositoryService,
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

    fun running(): RepositoryRefreshRun? = current

    fun latest(): RepositoryRefreshRun? = store.latest()

    /** Starts the scheduled run when it is due. */
    @Synchronized
    fun tick() {
        if (closed || current != null) return
        val next = nextScheduledAt() ?: return
        if (now() < next) return
        store.markScheduled(now())
        start(RepositoryRefreshOrigin.SCHEDULED)
    }

    /** Starts a refresh of every repository now, outside the schedule. */
    @Synchronized
    fun startManual(): RepositoryRefreshRun {
        if (closed || current != null) throw AutomationFailure(AutomationFailure.REFRESH_ALREADY_RUNNING)
        return start(RepositoryRefreshOrigin.MANUAL)
    }

    private fun start(origin: RepositoryRefreshOrigin): RepositoryRefreshRun {
        val run = RepositoryRefreshRun(origin, now())
        current = run
        runner.submit { execute(run) }
        return run
    }

    private fun execute(run: RepositoryRefreshRun) {
        val finished =
            try {
                val results = repositories.refreshAll()
                val failed = results.count { it.errorCode != null }
                run.copy(
                    finishedAt = now(),
                    refreshed = results.size - failed,
                    failed = failed,
                    updatesAvailable = repositories.offers().count { it.source.newerThanInstalled },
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
