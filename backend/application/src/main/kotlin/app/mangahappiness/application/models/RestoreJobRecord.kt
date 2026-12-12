package app.mangahappiness.application.models

/** A download record of the backup: its job and the work and chapter it belongs to. */
data class RestoreJobRecord(
    val jobId: String,
    val libraryId: String?,
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
)
