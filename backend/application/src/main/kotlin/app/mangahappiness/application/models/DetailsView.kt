package app.mangahappiness.application.models

data class DetailsView(
    val manga: MangaView,
    val chapters: List<ChapterView>,
    val obtainedAt: Long? = null,
    val addedAt: Long? = null,
    val chaptersObtainedAt: Long? = null,
    val chaptersNeedRefresh: Boolean = false,
)
