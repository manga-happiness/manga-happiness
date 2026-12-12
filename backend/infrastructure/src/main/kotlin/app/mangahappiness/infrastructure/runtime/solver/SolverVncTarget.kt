package app.mangahappiness.infrastructure.runtime.solver

import java.nio.file.Path

/** The RFB unix socket of an open intervention browser whose solver started a virtual display. */
data class SolverVncTarget(
    val browser: String,
    val socket: Path,
)
