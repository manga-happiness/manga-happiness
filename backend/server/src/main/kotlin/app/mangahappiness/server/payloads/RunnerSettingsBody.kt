package app.mangahappiness.server.payloads

import app.mangahappiness.application.models.RunnerSettingsView
import kotlinx.serialization.Serializable

@Serializable
data class RunnerSettingsBody(
    val idleMinutes: Int,
    val recycleMegabytes: Int?,
    val workers: Int,
    val workersInUse: Int,
    val maxWorkers: Int,
    val solverIdleMinutes: Int,
    /** The challenge solvers in the order they are tried. */
    val solvers: List<ChallengeSolverBody>,
    val imageOverflowEnabled: Boolean,
    val imageOverflowQuotaMegabytes: Int,
    val stalledClientSeconds: Int,
    val updatePolicy: String,
    val onlineImagesPerReading: Int,
    /** Read only: the User-Agent sessions share with the challenge browser. */
    val browserUserAgent: String?,
) {
    companion object {
        fun of(view: RunnerSettingsView): RunnerSettingsBody {
            val value = view.settings
            return RunnerSettingsBody(
                value.idleMinutes,
                value.recycleMegabytes,
                value.workers,
                view.workersInUse,
                view.maxWorkers,
                value.solverIdleMinutes,
                value.solvers.map(ChallengeSolverBody::of),
                value.imageOverflowEnabled,
                value.imageOverflowQuotaMegabytes,
                value.stalledClientSeconds,
                value.updatePolicy.name,
                value.onlineImagesPerReading,
                view.browserUserAgent,
            )
        }
    }
}
