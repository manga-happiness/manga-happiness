package app.mangahappiness.application.models

import app.mangahappiness.domain.models.runner.RunnerSettings

/** Saved runner settings with the workers in use and the maximum the processors available allow now. */
data class RunnerSettingsView(
    val settings: RunnerSettings,
    val workersInUse: Int,
    val maxWorkers: Int,
)
