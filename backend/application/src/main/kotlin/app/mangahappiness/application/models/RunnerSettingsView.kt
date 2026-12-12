package app.mangahappiness.application.models

import app.mangahappiness.domain.models.runner.RunnerSettings

/**
 * Saved runner settings with the workers in use, the maximum the processors available allow now and the User-Agent
 * sessions share with FlareSolverr and the challenge browser (null while unknown).
 */
data class RunnerSettingsView(
    val settings: RunnerSettings,
    val workersInUse: Int,
    val maxWorkers: Int,
    val browserUserAgent: BrowserUserAgent? = null,
)
