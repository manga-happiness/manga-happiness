package app.mangahappiness.application.models

/** Limit the runner currently applies; `configured` is false until the backend sent one. */
data class RuntimeChallengeSolver(
    val maxConcurrent: Int,
    val configured: Boolean,
)
