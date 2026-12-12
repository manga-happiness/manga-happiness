package app.mangahappiness.application.models

/** Work that keeps the runner alive between operations. */
enum class RunnerLeaseKind {
    /** An online reading whose `readingId` is still valid. */
    READING,

    /** The download queue has work in execution. */
    DOWNLOAD,

    /** A chapter check round is running. */
    CHAPTER_CHECK,
}
