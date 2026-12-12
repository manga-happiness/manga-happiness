package app.mangahappiness.domain.models.library

/** What happened to one work in a chapter check. */
enum class CheckOutcome {
    CHECKED,
    SKIPPED,
    FAILED,
}
