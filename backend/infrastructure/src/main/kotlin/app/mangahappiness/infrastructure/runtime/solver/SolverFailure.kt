package app.mangahappiness.infrastructure.runtime.solver

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A failed solver request: [error] is the contract `Error` object relayed to the runner as is
 * (the solver's own, already validated, or one built here with [of]).
 */
class SolverFailure(
    val error: JsonObject,
) : RuntimeException("Solver request failed") {
    val code: String get() = (error["code"] as? JsonPrimitive)?.content ?: UNAVAILABLE

    companion object {
        const val UNAVAILABLE = "CHALLENGE_SOLVER_UNAVAILABLE"
        const val TIMEOUT = "CHALLENGE_SOLVER_TIMEOUT"
        const val BROWSER_LOST = "BROWSER_LOST"

        /** A contract `Error` with a fixed, value-free message. */
        fun error(
            code: String,
            message: String,
            retryable: Boolean = true,
        ): JsonObject =
            buildJsonObject {
                put("code", code)
                put("message", message)
                put("retryable", retryable)
            }

        fun of(
            code: String,
            message: String,
            retryable: Boolean = true,
        ) = SolverFailure(error(code, message, retryable))
    }
}
