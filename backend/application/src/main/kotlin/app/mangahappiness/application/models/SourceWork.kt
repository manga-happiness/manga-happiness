package app.mangahappiness.application.models

data class SourceWork(
    val id: String,
    val state: SourceWorkState,
    val sessionId: String,
    val generation: Long,
    val interventionId: String? = null,
    val errorCode: String? = null,
    val retryable: Boolean = false,
    /**
     * For `SERVER_BLOCKED`, when the source's pause of verifications ends; for `SOURCE_LIMITED`, when the site accepts
     * another attempt (epoch milliseconds).
     */
    val pausedUntil: Long? = null,
    /** For `HTTP_ERROR`: the status the site answered with, when the source reported one. */
    val httpStatus: Int? = null,
)
