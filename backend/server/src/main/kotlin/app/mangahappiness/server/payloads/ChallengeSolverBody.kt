package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.runner.ChallengeSolver
import app.mangahappiness.domain.models.runner.RunnerRuleViolation
import app.mangahappiness.domain.models.runner.SolverScope
import app.mangahappiness.domain.models.runner.SolverService
import app.mangahappiness.server.http.InvalidRequest
import kotlinx.serialization.Serializable
import java.util.UUID

/** One challenge solver of the ordered list; a new one has no [id] until it is saved. */
@Serializable
data class ChallengeSolverBody(
    val id: String? = null,
    val name: String? = null,
    val url: String? = null,
    val enabled: Boolean = true,
    val timeoutSeconds: Int? = null,
    /** `TRAWL` or `FLARESOLVERR`. */
    val service: String? = null,
    /** `CHALLENGES`, `PAGES` and `SITE_CHECKS`. */
    val scopes: List<String>? = null,
) {
    /** The solver at [position] of the list, which names the entry a refusal is about. */
    fun solver(position: Int): ChallengeSolver =
        ChallengeSolver(
            id ?: UUID.randomUUID().toString(),
            name?.trim() ?: throw RunnerRuleViolation(RunnerRuleViolation.INVALID_SOLVER_NAME, position),
            url?.trim() ?: throw RunnerRuleViolation(RunnerRuleViolation.INVALID_SOLVER_URL, position),
            enabled,
            timeoutSeconds ?: throw RunnerRuleViolation(RunnerRuleViolation.INVALID_SOLVER_TIMEOUT, position),
            SolverService.entries.firstOrNull { it.name == service } ?: throw InvalidRequest(),
            (scopes ?: throw RunnerRuleViolation(RunnerRuleViolation.INVALID_SOLVER_SCOPE, position)).mapTo(LinkedHashSet()) { scope ->
                SolverScope.entries.firstOrNull { it.name == scope } ?: throw InvalidRequest()
            },
        )

    companion object {
        fun of(solver: ChallengeSolver) =
            ChallengeSolverBody(
                solver.id,
                solver.name,
                solver.url,
                solver.enabled,
                solver.timeoutSeconds,
                solver.service.name,
                solver.scopes.sorted().map { it.name },
            )
    }
}
