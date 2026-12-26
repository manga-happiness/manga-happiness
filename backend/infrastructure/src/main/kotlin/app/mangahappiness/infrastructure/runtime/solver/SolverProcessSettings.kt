package app.mangahappiness.infrastructure.runtime.solver

import app.mangahappiness.domain.models.runner.ChallengeSolver
import java.time.Duration

/**
 * Tunables of the solver processes, read by the solver bridge whenever it needs them: the idle
 * period on every check, the challenge solvers on every attempt. The number of slots is the persisted
 * challenge-solver limit, applied separately through [ProcessSolverBridge.limit].
 *
 * - [idlePeriod]: time a solver process may stay without a resolution or browser before it is
 *   stopped; zero disables the idle stop.
 * - [solvers]: the challenge solvers in the order they are tried; without an enabled one automatic
 *   resolutions fail with the retryable `CHALLENGE_SOLVER_UNAVAILABLE` (browsers still work).
 */
data class SolverProcessSettings(
    val idlePeriod: Duration = DEFAULT_IDLE_PERIOD,
    val solvers: List<ChallengeSolver> = emptyList(),
    val handshakeTimeout: Duration = DEFAULT_HANDSHAKE_TIMEOUT,
    val stopTimeout: Duration = DEFAULT_STOP_TIMEOUT,
) {
    init {
        require(!idlePeriod.isNegative) { "Idle period must not be negative" }
        require(!handshakeTimeout.isNegative && !handshakeTimeout.isZero) { "Handshake timeout must be positive" }
        require(!stopTimeout.isNegative) { "Stop timeout must not be negative" }
    }

    companion object {
        val DEFAULT_IDLE_PERIOD: Duration = Duration.ofMinutes(5)
        val DEFAULT_HANDSHAKE_TIMEOUT: Duration = Duration.ofSeconds(30)
        val DEFAULT_STOP_TIMEOUT: Duration = Duration.ofSeconds(10)
    }
}
