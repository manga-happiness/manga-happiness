package app.mangahappiness.domain.models.source.session

data class Intervention(
    val id: String,
    val sessionId: String,
    val sourceId: String,
    val state: String,
    val reason: String,
    val operationIds: List<String>,
    val revision: Long,
    val updatedAt: Long,
    val browserAvailable: Boolean = false,
    val sourceRevision: String? = null,
    /** When the runner gives up waiting for this intervention; known only from the live runner state. */
    val expiresAt: Long? = null,
    /**
     * Why it ended, once its state is terminal: `RESOLVED`, `EXPIRED`, `NO_LONGER_NEEDED`, `CANCELLED`,
     * `BROWSER_LOST`, `BROWSER_FAILED`, `SERVER_BLOCKED` or `RUNNER_STOPPED`.
     */
    val endReason: String? = null,
) {
    companion object {
        val TERMINAL_STATES = setOf("RESOLVED", "EXPIRED", "CANCELLED", "BROWSER_LOST")
    }
}
