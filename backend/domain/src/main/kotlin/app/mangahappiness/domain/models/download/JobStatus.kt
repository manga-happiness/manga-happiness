package app.mangahappiness.domain.models.download

enum class JobStatus {
    QUEUED,
    FETCHING_PAGES,
    DOWNLOADING,
    WAITING_FOR_HUMAN,
    PAUSED,
    PROCESSING,
    COMPLETED,
    COMPLETED_WITH_WARNING,
    FAILED,
    CANCELLED,
    ;

    val terminal: Boolean get() = this in setOf(COMPLETED, COMPLETED_WITH_WARNING, FAILED, CANCELLED)
}
