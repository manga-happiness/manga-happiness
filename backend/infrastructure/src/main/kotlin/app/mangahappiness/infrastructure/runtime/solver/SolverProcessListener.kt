package app.mangahappiness.infrastructure.runtime.solver

import kotlinx.serialization.json.JsonObject

/** Events of one [SolverProcess], called on its stdout reader thread; implementations must not block. */
interface SolverProcessListener {
    /** A `browser-observation` header (with its optional `decision`), already validated. */
    fun observation(
        process: SolverProcess,
        header: JsonObject,
    )

    /** The solver reported [browser] lost (closed or crashed on its own). */
    fun browserLost(
        process: SolverProcess,
        browser: String,
    )

    /** The process's channel ended; its pending requests already failed. */
    fun ended(process: SolverProcess)
}
