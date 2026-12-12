package app.mangahappiness.infrastructure.runtime.process

/**
 * One runner start: its [launch] command, the [environment] it adds to the explicit runner
 * environment (only names [RunnerEnvironment] admits) and the [release] archive hash it runs, null
 * for the bundled runner or the development command.
 */
data class RunnerStart(
    val launch: RunnerLaunch,
    val environment: Map<String, String> = emptyMap(),
    val release: String? = null,
)
