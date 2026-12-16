package app.mangahappiness.domain.models.library

/** What happened to one work in a chapter check; [PENDING] works were planned but not checked yet. */
enum class CheckOutcome {
    PENDING,
    CHECKED,
    SKIPPED,
    FAILED,
}
