package app.mangahappiness.application.models

/** A marked item of an import in the queue that still has to import chapter [chapterId] of work [libraryId]. */
data class ImportQueuedChapter(
    val sessionId: String,
    val libraryId: String,
    val chapterId: String,
)
