package app.mangahappiness.infrastructure.runtime.process

import java.nio.file.Path

/** Starts runner processes; tests replace it with in-memory processes. */
fun interface RunnerProcessLauncher {
    /** Starts [command] with exactly [environment] in [directory]; throws [java.io.IOException] when it cannot start. */
    fun start(
        command: List<String>,
        environment: Map<String, String>,
        directory: Path,
    ): RunnerProcess
}
