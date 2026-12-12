package app.mangahappiness.domain.models.imports

/**
 * The step a chapter import session is in: files arrive while [UPLOADING], are read while [ANALYZING],
 * reviewed in [REVIEW], applied while [APPLYING] and reported when [DONE]. A [DISCARDED] session has
 * no files left.
 */
enum class ImportSessionState {
    UPLOADING,
    ANALYZING,
    REVIEW,
    APPLYING,
    DONE,
    DISCARDED,
    ;

    /** Whether the session is still open: not reported, not discarded. */
    val open: Boolean get() = this != DONE && this != DISCARDED
}
