package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.runner.RunnerRuleViolation
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.domain.models.runner.RunnerUpdatePolicy
import app.mangahappiness.server.http.InvalidRequest
import kotlinx.serialization.Serializable

@Serializable
data class RunnerSettingsRequest(
    val idleMinutes: Int? = null,
    val recycleMegabytes: Int? = null,
    val workers: Int? = null,
    val solverIdleMinutes: Int? = null,
    val flareSolverrUrl: String? = null,
    val flareSolverrTimeoutSeconds: Int? = null,
    val imageOverflowEnabled: Boolean? = null,
    val imageOverflowQuotaMegabytes: Int? = null,
    val stalledClientSeconds: Int? = null,
    val updatePolicy: String? = null,
    val onlineImagesPerReading: Int? = null,
) {
    fun settings(): RunnerSettings =
        RunnerSettings(
            idleMinutes = idleMinutes ?: throw RunnerRuleViolation(RunnerRuleViolation.INVALID_IDLE),
            recycleMegabytes = recycleMegabytes,
            workers = workers ?: throw RunnerRuleViolation(RunnerRuleViolation.INVALID_WORKERS),
            solverIdleMinutes = solverIdleMinutes ?: throw RunnerRuleViolation(RunnerRuleViolation.INVALID_SOLVER_IDLE),
            flareSolverrUrl = flareSolverrUrl?.trim()?.ifEmpty { null },
            flareSolverrTimeoutSeconds =
                flareSolverrTimeoutSeconds ?: throw RunnerRuleViolation(RunnerRuleViolation.INVALID_FLARESOLVERR_TIMEOUT),
            imageOverflowEnabled = imageOverflowEnabled ?: throw InvalidRequest(),
            imageOverflowQuotaMegabytes =
                imageOverflowQuotaMegabytes ?: throw RunnerRuleViolation(RunnerRuleViolation.INVALID_OVERFLOW_QUOTA),
            stalledClientSeconds = stalledClientSeconds ?: throw RunnerRuleViolation(RunnerRuleViolation.INVALID_STALLED_CLIENT),
            updatePolicy = RunnerUpdatePolicy.entries.firstOrNull { it.name == updatePolicy } ?: throw InvalidRequest(),
            onlineImagesPerReading = onlineImagesPerReading ?: throw RunnerRuleViolation(RunnerRuleViolation.INVALID_ONLINE_IMAGES),
        )
}
