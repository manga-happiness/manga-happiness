package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.runner.ChallengeSolver
import app.mangahappiness.domain.models.runner.SolverScope

/** Which challenge solver a verification tries next, and for how long. */
object ChallengeSolverBusinessService {
    /** The solvers with [scope] a verification that already tried [exclude] may still use, in order. */
    fun remaining(
        solvers: List<ChallengeSolver>,
        exclude: Set<String>,
        scope: SolverScope,
    ): List<ChallengeSolver> = solvers.filter { it.enabled && scope in it.scopes && it.id !in exclude }

    /**
     * The longest an attempt with the first of [remaining] may take, in milliseconds: its own limit and, when someone
     * waits on screen for at most [left] milliseconds, an equal share of that time among the solvers still to try.
     */
    fun attemptMillis(
        remaining: List<ChallengeSolver>,
        left: Long?,
    ): Long {
        val limit = remaining.first().timeoutSeconds * 1000L
        return if (left == null) limit else minOf(limit, left / remaining.size)
    }
}
