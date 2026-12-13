package app.mangahappiness.domain.models.mihon

/**
 * A backup chapter kept for the personal import: its upstream [url], what the backup says about it,
 * the chapter ID or number the source converted ([chapterId], [sourceNumber]) and when it was last
 * read ([lastRead], epoch milliseconds).
 */
data class MihonWorkChapter(
    val url: String,
    val name: String,
    val backupNumber: Float,
    val read: Boolean,
    val lastPageRead: Long,
    val chapterId: String? = null,
    val sourceNumber: String? = null,
    val lastRead: Long? = null,
    val belongsToUpstreamWork: Boolean = true,
)
