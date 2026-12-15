package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.infrastructure.runtime.images.ImageBufferSettings
import app.mangahappiness.infrastructure.runtime.process.RunnerProcessSettings
import app.mangahappiness.infrastructure.runtime.solver.SolverProcessSettings
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong

/**
 * The persisted runner settings as the tunables of the runner supervisor, the solver processes and
 * the image buffer. Readers call these on every check or new operation, so the saved values are
 * cached for [ttl] to keep those paths off the database; a save [invalidate]s the cache once committed, so
 * work started after it (such as asking FlareSolverr at its new address) sees the saved values.
 */
class RunnerTunables(
    private val store: RunnerSettingsStore,
    private val ttl: Duration = Duration.ofSeconds(2),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Cached(
        val at: Long,
        val value: RunnerSettings,
        val generation: Long,
    )

    @Volatile private var cached: Cached? = null
    private val generation = AtomicLong()

    /** The saved settings, at most [ttl] old and never older than the last [invalidate]; the defaults when the store cannot be read. */
    fun settings(): RunnerSettings {
        val now = clock()
        val current = generation.get()
        cached?.let { if (it.generation == current && now - it.at < ttl.toMillis()) return it.value }
        val value = runCatching { store.runnerSettings() }.getOrElse { cached?.value ?: RunnerSettings() }
        // A read that began before an invalidation may hold the previous values: it is served but not kept.
        if (generation.get() == current) cached = Cached(now, value, current)
        return value
    }

    /** Drops the cached settings after a committed save, so the next reader reads the store. */
    fun invalidate() {
        generation.incrementAndGet()
        cached = null
    }

    fun process(): RunnerProcessSettings =
        settings().let {
            RunnerProcessSettings(
                idlePeriod = Duration.ofMinutes(it.idleMinutes.toLong()),
                recycleRssBytes = it.recycleMegabytes?.let { megabytes -> megabytes.toLong() * MEGABYTE },
                workers = it.workers,
            )
        }

    fun solver(): SolverProcessSettings =
        settings().let {
            SolverProcessSettings(
                idlePeriod = Duration.ofMinutes(it.solverIdleMinutes.toLong()),
                flareSolverrUrl = it.flareSolverrUrl,
                flareSolverrTimeout = Duration.ofSeconds(it.flareSolverrTimeoutSeconds.toLong()),
            )
        }

    fun imageBuffers(): ImageBufferSettings =
        settings().let {
            ImageBufferSettings(
                overflowEnabled = it.imageOverflowEnabled,
                overflowQuotaBytes = it.imageOverflowQuotaMegabytes.toLong() * MEGABYTE,
                stalledClientTimeout = Duration.ofSeconds(it.stalledClientSeconds.toLong()),
            )
        }

    private companion object {
        const val MEGABYTE = 1024L * 1024
    }
}
