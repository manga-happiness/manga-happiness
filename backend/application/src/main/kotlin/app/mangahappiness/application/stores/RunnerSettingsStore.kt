package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.runner.RunnerSettings

/** The persisted runner settings (one row, defaults until saved). */
interface RunnerSettingsStore {
    fun runnerSettings(): RunnerSettings

    fun saveRunnerSettings(settings: RunnerSettings)
}
