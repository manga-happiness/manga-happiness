package app.mangahappiness.application.models

data class ManagementSnapshot(
    val cursor: Long,
    val jobs: List<JobView>,
    val sessions: List<SessionView>,
    val interventions: List<InterventionView>,
)
