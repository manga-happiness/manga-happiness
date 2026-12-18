package app.mangahappiness.domain.models.imports

/** What the confirmation did with an item; [CANCELLED] items were left when their import was cancelled. */
enum class ImportOutcome {
    IMPORTED,
    SKIPPED,
    INVALID,
    FAILED,
    CANCELLED,
}
