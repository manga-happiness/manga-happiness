package app.mangahappiness.domain.models.mihon

/** A backup work in the review: waiting for a destination, matched, skipped, or its result after applying. */
enum class MihonWorkState {
    PENDING,
    MATCHED,
    SKIPPED,
    APPLIED,
    FAILED,
}
