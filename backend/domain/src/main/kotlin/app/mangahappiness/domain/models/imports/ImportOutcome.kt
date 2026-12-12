package app.mangahappiness.domain.models.imports

/** What the confirmation did with an item. */
enum class ImportOutcome {
    IMPORTED,
    SKIPPED,
    INVALID,
    FAILED,
}
