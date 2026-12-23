package app.mangahappiness.application.models

/**
 * The query behind an unsuccessful check of a library work, started at [startedAt] on its binding
 * [bindingRevision]. With [waitingInterventionId] the query still waits for a person to solve that
 * verification, so it has not failed yet.
 */
data class CheckAttempt(
    val startedAt: Long,
    val bindingRevision: Long,
    val waitingInterventionId: String? = null,
)
