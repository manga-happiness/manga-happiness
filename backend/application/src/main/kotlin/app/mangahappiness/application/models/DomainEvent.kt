package app.mangahappiness.application.models

/** An event written with the change that produced it, waiting to become webhook deliveries. */
data class DomainEvent(
    val id: String,
    val kind: String,
    val subject: String,
    val libraryId: String?,
    val payload: Map<String, Any?>,
    val createdAt: Long,
)
