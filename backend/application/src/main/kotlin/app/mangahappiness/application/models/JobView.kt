package app.mangahappiness.application.models

/**
 * A job of the queue or the history. [outputPath], [outputFileCount] and [outputRemoved] come from
 * the downloaded chapter with the job's id: a completed job without one shows its files removed.
 */
data class JobView(
    val id: String,
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val mangaTitle: String,
    val chapterName: String,
    val status: String,
    val completedPages: Int,
    val sourcePageCount: Int,
    val outputFileCount: Int,
    val errorCode: String?,
    val warning: String?,
    val interventionId: String?,
    val outputPath: String?,
    val saveAsCbz: Boolean,
    val splitTallImages: Boolean,
    val splitTargetHeightPx: Int,
    val revision: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val mangaUrl: String? = null,
    val chapterUrl: String? = null,
    val coverUrl: String? = null,
    val inLibrary: Boolean = false,
    val libraryId: String? = null,
    val librarySourceId: String? = null,
    val outputRemoved: Boolean = false,
    /** `MANUAL`, or `AUTOMATIC` for a job admitted for a discovered chapter. */
    val origin: String = "MANUAL",
    /** Whether the job's work is NSFW: its library work's effective value, otherwise its installed source's. */
    val nsfw: Boolean = false,
    /** When the site accepts another attempt, while the job waits for it (epoch milliseconds). */
    val waitsUntil: Long? = null,
)
