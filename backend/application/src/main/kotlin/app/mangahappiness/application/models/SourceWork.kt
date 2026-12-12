package app.mangahappiness.application.models

data class SourceWork(
    val id: String,
    val state: SourceWorkState,
    val sessionId: String,
    val generation: Long,
    val interventionId: String? = null,
    val errorCode: String? = null,
    val retryable: Boolean = false,
)
