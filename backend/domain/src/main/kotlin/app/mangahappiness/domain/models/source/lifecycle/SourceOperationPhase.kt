package app.mangahappiness.domain.models.source.lifecycle

enum class SourceOperationPhase {
    PREPARING,
    WAITING_FOR_DOWNLOADS,
    WAITING_FOR_RUNTIME,
    ACTIVATING,
    REMOVING,
    CLEANUP_PENDING,
    RECONCILING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    ;

    val terminal: Boolean get() = this in setOf(SUCCEEDED, FAILED, CANCELLED)
}
