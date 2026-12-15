package app.mangahappiness.application.services

import app.mangahappiness.application.RunnerAdministration
import app.mangahappiness.application.RunnerReleaseFailure
import app.mangahappiness.application.RunnerReleases
import app.mangahappiness.application.models.BrowserUserAgent
import app.mangahappiness.application.models.RunnerProcessStatus
import app.mangahappiness.application.models.RunnerReleaseOverview
import app.mangahappiness.application.models.RunnerSettingsView
import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.domain.models.runner.RunnerUpdatePolicy
import kotlin.random.Random

/**
 * The "Runner" tab of "Configurações do servidor": runner settings, the process state with its
 * restart, and runner releases with the update policy. [tick] runs the periodic release check,
 * spaced by [CHECK_INTERVAL] plus a random jitter: [RunnerUpdatePolicy.OFF] never contacts the
 * origin automatically, [RunnerUpdatePolicy.NOTIFY] only checks and
 * [RunnerUpdatePolicy.AUTOMATIC] also installs the highest eligible release for the next start.
 */
class RunnerAdministrationService(
    private val store: RunnerSettingsStore,
    private val releases: RunnerReleases,
    private val runner: RunnerAdministration,
    private val availableProcessors: () -> Int = { Runtime.getRuntime().availableProcessors() },
    private val now: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
    /** The User-Agent sessions share with FlareSolverr and the challenge browser. */
    private val browserUserAgent: () -> BrowserUserAgent? = { null },
    /** Another FlareSolverr address was saved: its User-Agent is asked again, outside the request. */
    private val flareSolverrChanged: () -> Unit = {},
    /** Settings were saved and committed: runs before the other effects, so they see the saved values. */
    private val saved: () -> Unit = {},
) {
    @Volatile private var nextCheckAt: Long? = null

    fun settings(): RunnerSettingsView = view(store.runnerSettings())

    /** Saves [settings]; workers above the processors available now are refused unless already saved. */
    @Synchronized
    fun save(settings: RunnerSettings): RunnerSettingsView = save(settings) { it() }

    /** Saves [settings] inside the caller's transaction; the release check schedule resets after [afterCommit]. */
    @Synchronized
    fun save(
        settings: RunnerSettings,
        afterCommit: (() -> Unit) -> Unit,
    ): RunnerSettingsView {
        val previous = store.runnerSettings()
        settings.checkWorkers(availableProcessors(), previous.workers)
        store.saveRunnerSettings(settings)
        val policyChanged = settings.updatePolicy != previous.updatePolicy
        val flareSolverrMoved = settings.flareSolverrUrl != previous.flareSolverrUrl
        // One action: a caller may keep a single after-commit action per service.
        afterCommit {
            saved()
            if (policyChanged) nextCheckAt = null
            if (flareSolverrMoved) flareSolverrChanged()
        }
        return view(settings)
    }

    fun status(): RunnerProcessStatus = runner.status()

    fun releases(): RunnerReleaseOverview = releases.overview()

    /** Operations a restart would interrupt now, for the confirmation. */
    fun restartImpact(): Int = runner.activeOperations()

    fun restart(): Int = runner.restart()

    fun check(): RunnerReleaseOverview = releases.check()

    fun install(version: String): RunnerReleaseOverview = releases.install(version)

    fun returnToPrevious(): RunnerReleaseOverview = releases.returnToPrevious()

    fun returnToBundled(): RunnerReleaseOverview = releases.returnToBundled()

    /** The periodic release check of the update policy; failures wait for the next interval. */
    fun tick() {
        val policy = store.runnerSettings().updatePolicy
        if (policy == RunnerUpdatePolicy.OFF) {
            nextCheckAt = null
            return
        }
        val current = now()
        val due = nextCheckAt ?: (current + jitter(FIRST_CHECK_JITTER)).also { nextCheckAt = it }
        if (current < due) return
        nextCheckAt = current + CHECK_INTERVAL + jitter(CHECK_JITTER)
        if (releases.overview().unavailable != null) return
        try {
            releases.check()
            if (policy == RunnerUpdatePolicy.AUTOMATIC) releases.installAutomatically()
        } catch (failure: RunnerReleaseFailure) {
            failure.retryAt?.let { retry -> nextCheckAt = maxOf(nextCheckAt ?: retry, retry) }
        }
    }

    private fun jitter(bound: Long): Long = random.nextLong(bound)

    private fun view(settings: RunnerSettings): RunnerSettingsView {
        val processors = availableProcessors().coerceAtLeast(1)
        return RunnerSettingsView(settings, settings.workersInUse(processors), processors, browserUserAgent())
    }

    companion object {
        const val CHECK_INTERVAL = 12L * 60 * 60 * 1000
        private const val CHECK_JITTER = 60L * 60 * 1000
        private const val FIRST_CHECK_JITTER = 30L * 60 * 1000
    }
}
