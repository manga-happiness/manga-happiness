package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.infrastructure.runtime.images.ImageBufferSettings
import app.mangahappiness.infrastructure.runtime.process.RunnerProcessSettings
import app.mangahappiness.infrastructure.runtime.solver.SolverProcessSettings
import java.time.Duration

/**
 * The persisted runner settings as the tunables of the runner supervisor, the solver processes and
 * the image buffer. Readers call these on every check or new operation, so the saved values are
 * cached for [ttl] to keep those paths off the database; a save is visible within that time.
 */
class RunnerTunables(
    private val store: RunnerSettingsStore,
    private val ttl: Duration = Duration.ofSeconds(2),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile private var cached: Pair<Long, RunnerSettings>? = null

    /** The saved settings, at most [ttl] old; the defaults when the store cannot be read. */
    fun settings(): RunnerSettings {
        val now = clock()
        cached?.let { (at, value) -> if (now - at < ttl.toMillis()) return value }
        val value = runCatching { store.runnerSettings() }.getOrElse { cached?.second ?: RunnerSettings() }
        cached = now to value
        return value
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
