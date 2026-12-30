package app.mangahappiness.server.routes.runner

import app.mangahappiness.application.RunnerReleaseFailure
import app.mangahappiness.application.models.RunnerProcessStatus
import app.mangahappiness.application.models.RunnerReleaseOffer
import app.mangahappiness.application.models.RunnerReleaseOverview
import app.mangahappiness.application.models.RunnerSettingsView
import app.mangahappiness.domain.models.runner.RunnerRuleViolation
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.domain.models.runner.RunnerUpdatePolicy
import app.mangahappiness.server.http.ApiError
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.InvalidRequest
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.payloads.RunnerSettingsBody
import app.mangahappiness.server.payloads.RunnerSettingsRequest
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

/**
 * The "Runner" tab of "Configurações do servidor", administrators only: runner settings, the
 * process state with its restart, and runner releases with the update policy. The launch command
 * is never part of any request or answer. Every answer is `no-store`.
 */
fun Route.runnerRoutes() {
    val runner = application.components.sources.runnerAdministration
    route("/api/settings/runner") {
        get { call.respondFresh(RunnerSettingsBody.of(call.blocking { runner.settings() })) }
        put {
            val request = call.receiveJson<RunnerSettingsRequest>()
            call.respondFresh(RunnerSettingsBody.of(call.blocking { runner.save(request.settings()) }))
        }
        get("/status") {
            call.respondFresh(
                call.blocking { RunnerStatusBody(RunnerProcessBody.of(runner.status()), RunnerReleasesBody.of(runner.releases())) },
            )
        }
        get("/restart") { call.respondFresh(RunnerRestartBody(call.blocking { runner.restartImpact() })) }
        post("/restart") { call.respondFresh(RunnerRestartBody(call.blocking { runner.restart() })) }
        post("/releases/check") { call.respondFresh(RunnerReleasesBody.of(call.blocking { runner.check() })) }
        post("/releases/install") {
            val version = call.receiveJson<RunnerInstallRequest>().version?.takeIf { it.length in 1..64 } ?: throw InvalidRequest()
            call.respondFresh(RunnerReleasesBody.of(call.blocking { runner.install(version) }))
        }
        post("/releases/previous") { call.respondFresh(RunnerReleasesBody.of(call.blocking { runner.returnToPrevious() })) }
        post("/releases/bundled") { call.respondFresh(RunnerReleasesBody.of(call.blocking { runner.returnToBundled() })) }
    }
}

/** Runner setting violations answer 400 and release failures their status, each with its stable code. */
fun StatusPagesConfig.runnerErrors() {
    exception<RunnerRuleViolation> { call, error ->
        ApiErrors.respond(call, HttpStatusCode.BadRequest, ApiError(error.code, item = error.item), CacheControls.NO_STORE)
    }
    exception<RunnerReleaseFailure> { call, error ->
        val status =
            when (error.code) {
                RunnerReleaseFailure.NOT_FOUND -> {
                    HttpStatusCode.NotFound
                }

                RunnerReleaseFailure.ORIGIN_UNAVAILABLE, RunnerReleaseFailure.RATE_LIMITED -> {
                    HttpStatusCode.ServiceUnavailable
                }

                RunnerReleaseFailure.INVALID_SIGNATURE, RunnerReleaseFailure.INVALID_HASH, RunnerReleaseFailure.INVALID_MANIFEST,
                RunnerReleaseFailure.INVALID_ARCHIVE, RunnerReleaseFailure.REDIRECT_REFUSED,
                -> {
                    HttpStatusCode.UnprocessableEntity
                }

                else -> {
                    HttpStatusCode.Conflict
                }
            }
        val retryAfter = error.retryAt?.let { ((it - System.currentTimeMillis()) / 1000).coerceAtLeast(1) }
        ApiErrors.respond(call, status, ApiError(error.code, retryAfterSeconds = retryAfter), CacheControls.NO_STORE)
    }
}

@Serializable
private data class RunnerStatusBody(
    val process: RunnerProcessBody,
    val releases: RunnerReleasesBody,
)

@Serializable
private data class RunnerProcessBody(
    val state: String,
    val generation: Long?,
    val version: String?,
    val release: Boolean,
    val residentBytes: Long?,
    val activeOperations: Int,
    val lastEnd: String?,
    val failure: String?,
    /** Whether it tries several solvers and delivers their pages, which an older release does not; null while stopped. */
    val severalSolvers: Boolean?,
    /** Whether it passes the checks of a site in the browser of a solver; null while stopped. */
    val siteChecks: Boolean?,
) {
    companion object {
        fun of(status: RunnerProcessStatus) =
            RunnerProcessBody(
                status.state,
                status.generation,
                status.version,
                status.release,
                status.residentBytes,
                status.activeOperations,
                status.lastEnd,
                status.failure,
                status.severalSolvers,
                status.siteChecks,
            )
    }
}

@Serializable
private data class RunnerReleasesBody(
    val unavailable: String?,
    val bundledVersion: String?,
    val activeVersion: String?,
    val previous: Boolean,
    val previousVersion: String?,
    val lastCheckAt: Long?,
    val lastCheckError: String?,
    val update: String?,
    val offers: List<RunnerOfferBody>,
    val rejected: List<RunnerRejectedBody>,
) {
    companion object {
        fun of(overview: RunnerReleaseOverview) =
            RunnerReleasesBody(
                overview.unavailable,
                overview.bundledVersion,
                overview.activeVersion,
                overview.previous,
                overview.previousVersion,
                overview.lastCheckAt,
                overview.lastCheckError,
                overview.update?.version,
                overview.offers.map(RunnerOfferBody::of),
                overview.rejected.map { RunnerRejectedBody(it.version, it.rejectionReason, it.rejectedAt) },
            )
    }
}

@Serializable
private data class RunnerOfferBody(
    val version: String,
    val eligible: Boolean,
    val reason: String?,
    val sourceId: String?,
    val sourceName: String?,
    val required: String?,
    val downloaded: Boolean,
    val active: Boolean,
    val newer: Boolean,
) {
    companion object {
        fun of(offer: RunnerReleaseOffer) =
            RunnerOfferBody(
                offer.version,
                offer.eligible,
                offer.ineligibility?.code,
                offer.ineligibility?.sourceId,
                offer.ineligibility?.sourceName,
                offer.ineligibility?.required,
                offer.downloaded,
                offer.active,
                offer.newer,
            )
    }
}

@Serializable
private data class RunnerRejectedBody(
    val version: String,
    val reason: String?,
    val rejectedAt: Long?,
)

@Serializable
private data class RunnerRestartBody(
    val operations: Int,
)

@Serializable
private data class RunnerInstallRequest(
    val version: String? = null,
)
