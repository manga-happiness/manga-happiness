package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.source.ChallengeSolverSettings
import kotlinx.serialization.Serializable

@Serializable
data class ChallengeSolverSettingsView(
    val maxConcurrent: Int,
) {
    companion object {
        fun of(value: ChallengeSolverSettings) = ChallengeSolverSettingsView(value.maxConcurrent)
    }
}
