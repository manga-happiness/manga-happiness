package app.mangahappiness.application.services

import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.stores.ChallengeSolverSettingsStore
import app.mangahappiness.domain.models.source.ChallengeSolverSettings

/**
 * Owns the durable challenge-solver concurrency and keeps the runner aligned with it. The value is
 * persisted first; delivery to the runner is best effort and repeated by [synchronize], which
 * also restores the limit after a runner restart.
 */
class ChallengeSolverService(
    private val store: ChallengeSolverSettingsStore,
    private val runtime: SourceRuntime,
) {
    fun settings(): ChallengeSolverSettings = store.challengeSolverSettings()

    fun save(
        settings: ChallengeSolverSettings,
        afterCommit: (() -> Unit) -> Unit = { it() },
    ): ChallengeSolverSettings {
        store.saveChallengeSolverSettings(settings)
        afterCommit { runCatching { synchronize() } }
        return settings
    }

    /** Sends the persisted limit when the runner reports another value or none was applied yet. */
    fun synchronize(): Boolean {
        val wanted = store.challengeSolverSettings().maxConcurrent
        val current = runtime.challengeSolver()
        if (current.configured && current.maxConcurrent == wanted) return false
        runtime.configureChallengeSolver(wanted)
        return true
    }
}
