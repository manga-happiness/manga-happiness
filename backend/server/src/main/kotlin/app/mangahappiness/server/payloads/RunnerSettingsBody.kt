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
    val flareSolverrUrl: String?,
    val flareSolverrTimeoutSeconds: Int,
    val imageOverflowEnabled: Boolean,
    val imageOverflowQuotaMegabytes: Int,
    val stalledClientSeconds: Int,
    val updatePolicy: String,
    val onlineImagesPerReading: Int,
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
                value.flareSolverrUrl,
                value.flareSolverrTimeoutSeconds,
                value.imageOverflowEnabled,
                value.imageOverflowQuotaMegabytes,
                value.stalledClientSeconds,
                value.updatePolicy.name,
                value.onlineImagesPerReading,
            )
        }
    }
}
