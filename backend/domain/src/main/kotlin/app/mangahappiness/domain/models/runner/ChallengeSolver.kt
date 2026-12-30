package app.mangahappiness.domain.models.runner

import java.net.URI
import java.net.URISyntaxException

/**
 * A service that gets through a site's challenges and checks with a browser of its own: [service] says what API it
 * speaks and [scopes] what it is used for. Solvers are tried in the order of their list within a scope; [id] stays the
 * same when one is edited or moved, and [timeoutSeconds] is the longest one attempt may take.
 */
data class ChallengeSolver(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
    val service: SolverService = SolverService.FLARESOLVERR,
    val scopes: Set<SolverScope> = service.scopes,
) {
    companion object {
        const val DEFAULT_TIMEOUT_SECONDS = 60
        const val MIN_TIMEOUT_SECONDS = 10
        const val MAX_TIMEOUT_SECONDS = 600
        const val MAX_NAME_LENGTH = 80
        const val MAX_URL_LENGTH = 2048
        const val MAX_SOLVERS = 8
        private val ID = Regex("[A-Za-z0-9][A-Za-z0-9-]{0,63}")

        /** Refuses a list with an invalid or repeated entry, naming its position. */
        fun check(solvers: List<ChallengeSolver>) {
            if (solvers.size > MAX_SOLVERS) throw RunnerRuleViolation(RunnerRuleViolation.TOO_MANY_SOLVERS)
            val ids = HashSet<String>()
            val names = HashSet<String>()
            val servers = HashSet<String>()
            solvers.forEachIndexed { position, solver ->
                fun rule(
                    valid: Boolean,
                    code: String,
                ) {
                    if (!valid) throw RunnerRuleViolation(code, position)
                }
                rule(validName(solver.name), RunnerRuleViolation.INVALID_SOLVER_NAME)
                val server = server(solver.url)
                rule(server != null, RunnerRuleViolation.INVALID_SOLVER_URL)
                rule(
                    solver.timeoutSeconds in MIN_TIMEOUT_SECONDS..MAX_TIMEOUT_SECONDS,
                    RunnerRuleViolation.INVALID_SOLVER_TIMEOUT,
                )
                rule(validScopes(solver), RunnerRuleViolation.INVALID_SOLVER_SCOPE)
                rule(ID.matches(solver.id) && ids.add(solver.id), RunnerRuleViolation.DUPLICATE_SOLVER)
                rule(names.add(solver.name.lowercase()), RunnerRuleViolation.DUPLICATE_SOLVER)
                rule(servers.add(checkNotNull(server)), RunnerRuleViolation.DUPLICATE_SOLVER)
            }
        }

        private fun validScopes(solver: ChallengeSolver): Boolean =
            solver.scopes.isNotEmpty() && solver.service.scopes.containsAll(solver.scopes) &&
                (SolverScope.PAGES !in solver.scopes || SolverScope.CHALLENGES in solver.scopes)

        private fun validName(name: String): Boolean =
            name.isNotBlank() && name.length <= MAX_NAME_LENGTH && name.none { it.isISOControl() }

        /**
         * The scheme, host and port of an absolute http(s) address without credentials, fragment or control characters, or
         * null for any other. The protocol always uses the same path, so two addresses of one server are the same solver.
         */
        private fun server(value: String): String? {
            if (value.isEmpty() || value.length > MAX_URL_LENGTH) return null
            if (value.any { it.isWhitespace() || it.isISOControl() }) return null
            val uri =
                try {
                    URI(value)
                } catch (_: URISyntaxException) {
                    return null
                }
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null || uri.rawFragment != null) return null
            val port =
                if (uri.port != -1) {
                    uri.port
                } else if (scheme == "http") {
                    80
                } else {
                    443
                }
            return "$scheme://${uri.host.lowercase()}:$port"
        }
    }
}
