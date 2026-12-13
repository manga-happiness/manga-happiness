package app.mangahappiness.domain.models.runner

/**
 * The Node, Chromium and impit versions the application image ships, from its build file. An image older than
 * the impit client declares no [impit].
 */
data class RunnerEngines(
    val node: RunnerVersion,
    val chromium: RunnerVersion,
    val impit: RunnerVersion? = null,
)
