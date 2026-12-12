package app.mangahappiness.domain.models.download

/**
 * One copy of a chapter waiting for the reconciliation to choose the downloaded chapter that stays:
 * an output of a completed job migrated from before downloaded chapters existed, or a downloaded
 * chapter moved aside because the chapter list joined it with another. [outputPath] is the path as it
 * was recorded (absolute for a migrated job, possibly with another system's separators, or relative);
 * [chapter] carries every other field, with an empty relative path. Copies of one chapter are
 * ordered by completion, then admission, then [sequence], newest first.
 */
data class DownloadCandidate(
    val chapter: DownloadedChapter,
    val outputPath: String,
    val admittedAt: Long,
    val sequence: Long,
)
