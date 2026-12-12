package app.mangahappiness.application.models

/** What a chapter maintenance operation did with one downloaded chapter. */
sealed interface ChapterOperationResult {
    /** The output already matched the task and was not rewritten. */
    data object Unchanged : ChapterOperationResult

    /**
     * The output was replaced. [previousBytes] and [bytes] are its size before and after, [files]
     * counts the files the operation changed or wrote, and [detail] describes the change for the
     * chapter's log line (for example `converted from FOLDER to CBZ, 30 files`), without paths.
     * [line], when given, is the whole `INFO` line of the chapter, worded by the operation itself
     * (the image conversion's, through `ChapterConversionLog`), in place of the service's line built
     * from the label, [detail] and sizes.
     */
    data class Changed(
        val previousBytes: Long,
        val bytes: Long,
        val files: Int,
        val detail: String,
        val line: String? = null,
    ) : ChapterOperationResult
}
