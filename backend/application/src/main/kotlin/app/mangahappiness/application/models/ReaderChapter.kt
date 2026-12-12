package app.mangahappiness.application.models

/**
 * A chapter opened in the reader; it never names a download job. [commentsUrl] is the validated
 * public address of the opened chapter's discussion on the source site, when it is known.
 * [onlineConcurrency] is how many images an online reading transfers at the same time, read from
 * the runner settings when it opens; downloaded chapters have none.
 */
data class ReaderChapter(
    val origin: ReaderOrigin,
    val readingId: String,
    val chapter: ReaderChapterRef,
    val workTitle: String,
    val libraryId: String?,
    val images: List<ReaderImage>,
    val previous: ReaderChapterRef?,
    val next: ReaderChapterRef?,
    val commentsUrl: String? = null,
    val onlineConcurrency: Int? = null,
)
