package app.mangahappiness.application.models

/**
 * A downloaded chapter of a work, as the work screen shows it: its [downloadId], the chapter it holds
 * ([chapterId], with its key in a library work), the listed chapter it is read for
 * ([listedChapterId], the current version of its key, or the chapter itself) and whether it holds a
 * previous version of that chapter.
 */
data class DownloadedChapterView(
    val downloadId: String,
    val chapterId: String,
    val chapterKey: String?,
    val listedChapterId: String,
    val previousVersion: Boolean,
)
