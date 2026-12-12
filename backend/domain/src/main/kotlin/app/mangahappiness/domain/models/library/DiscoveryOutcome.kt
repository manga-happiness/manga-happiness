package app.mangahappiness.domain.models.library

/** What the automatic download did with one discovered chapter. */
enum class DiscoveryOutcome {
    ADMITTED,
    SKIPPED_DISABLED,
    SKIPPED_CATEGORY,
    SKIPPED_DUPLICATE,
    SKIPPED_SOURCE,
    FAILED,
}
