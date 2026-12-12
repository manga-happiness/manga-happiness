package app.mangahappiness.application.models

/**
 * The chapter a maintenance run is processing right now, kept only in memory: downloaded chapter
 * [downloadId] of run [runId], its work and chapter titles, and how many of its [filesTotal] files
 * (the manifest's `outputFileCount`) were already handled. For an image conversion a file counts
 * once inspected, kept or converted; for a container conversion, once written to the new output.
 */
data class ChapterMaintenanceProgress(
    val runId: String,
    val downloadId: String,
    val workTitle: String?,
    val chapterTitle: String?,
    val filesDone: Int,
    val filesTotal: Int,
)
