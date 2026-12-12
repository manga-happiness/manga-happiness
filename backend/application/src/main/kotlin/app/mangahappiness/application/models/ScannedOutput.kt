package app.mangahappiness.application.models

/** A platform output in the download folder and what its manifest declares; [identity] null when it has none. */
data class ScannedOutput(
    val jobId: String,
    val name: String,
    val sourceId: String?,
    val mangaId: String?,
    val chapterId: String?,
    val number: String?,
    val key: String?,
)
