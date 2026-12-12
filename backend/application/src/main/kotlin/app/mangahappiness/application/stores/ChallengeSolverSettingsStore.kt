package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.source.ChallengeSolverSettings

interface ChallengeSolverSettingsStore {
    fun challengeSolverSettings(): ChallengeSolverSettings

    fun saveChallengeSolverSettings(settings: ChallengeSolverSettings)
}
