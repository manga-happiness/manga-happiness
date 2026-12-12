package app.mangahappiness.domain.models.runner

/** The Node and Chromium versions the application image ships, from its build file. */
data class RunnerEngines(
    val node: RunnerVersion,
    val chromium: RunnerVersion,
)
