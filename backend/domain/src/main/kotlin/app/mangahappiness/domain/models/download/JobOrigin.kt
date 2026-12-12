package app.mangahappiness.domain.models.download

/**
 * Whether a person requested a job or the automatic download admitted it for a discovered chapter.
 * The chapter import and the restore create downloaded chapters, never jobs.
 */
enum class JobOrigin {
    MANUAL,
    AUTOMATIC,
    READAHEAD,
}
