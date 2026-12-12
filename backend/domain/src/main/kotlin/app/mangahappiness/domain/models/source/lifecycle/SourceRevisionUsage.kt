package app.mangahappiness.domain.models.source.lifecycle

data class SourceRevisionUsage(
    val sourceId: String,
    val revision: String,
    val activeLeases: Long,
    val draining: Boolean,
)
