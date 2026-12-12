package app.mangahappiness.infrastructure.runtime.solver

import java.time.Duration

/**
 * Tunables of the solver processes, read by the solver bridge whenever it needs them: the idle
 * period on every check, the FlareSolverr address and timeout when a solver process starts (they
 * travel in its `welcome`). The number of slots is the persisted challenge-solver limit, applied
 * separately through [ProcessSolverBridge.limit].
 *
 * - [idlePeriod]: time a solver process may stay without a resolution or browser before it is
 *   stopped; zero disables the idle stop.
 * - [flareSolverrUrl]: the FlareSolverr address; without it automatic resolutions fail with the
 *   retryable `CHALLENGE_SOLVER_UNAVAILABLE` (browsers still work).
 * - [flareSolverrTimeout]: the longest a background resolution may take (interactive ones take at
 *   most what remains of their operation deadline).
 */
data class SolverProcessSettings(
    val idlePeriod: Duration = DEFAULT_IDLE_PERIOD,
    val flareSolverrUrl: String? = null,
    val flareSolverrTimeout: Duration = DEFAULT_FLARESOLVERR_TIMEOUT,
    val handshakeTimeout: Duration = DEFAULT_HANDSHAKE_TIMEOUT,
    val stopTimeout: Duration = DEFAULT_STOP_TIMEOUT,
) {
    init {
        require(!idlePeriod.isNegative) { "Idle period must not be negative" }
        require(flareSolverrUrl == null || URL.matches(flareSolverrUrl)) { "FlareSolverr address must be http or https" }
        require(flareSolverrTimeout.toMillis() in 1_000..600_000) { "FlareSolverr timeout out of range" }
        require(!handshakeTimeout.isNegative && !handshakeTimeout.isZero) { "Handshake timeout must be positive" }
        require(!stopTimeout.isNegative) { "Stop timeout must not be negative" }
    }

    companion object {
        val DEFAULT_IDLE_PERIOD: Duration = Duration.ofMinutes(5)
        val DEFAULT_FLARESOLVERR_TIMEOUT: Duration = Duration.ofSeconds(60)
        val DEFAULT_HANDSHAKE_TIMEOUT: Duration = Duration.ofSeconds(30)
        val DEFAULT_STOP_TIMEOUT: Duration = Duration.ofSeconds(10)
        private val URL = Regex("https?://[^\\s]{1,8180}")
    }
}
