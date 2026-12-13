package app.mangahappiness.application.models

data class InterventionView(
    val id: String,
    val sourceId: String,
    val sessionId: String,
    val state: String,
    val reason: String,
    val revision: Long,
    val updatedAt: Long,
    val browserAvailable: Boolean,
    /** Why it ended, once its state is terminal. */
    val endReason: String? = null,
)
