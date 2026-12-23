package app.mangahappiness.application.models

data class DetailsView(
    val manga: MangaView,
    val chapters: List<ChapterView>,
    val obtainedAt: Long? = null,
    val addedAt: Long? = null,
    val chaptersObtainedAt: Long? = null,
    val chaptersNeedRefresh: Boolean = false,
    /** The other names of the work: a library work's, otherwise the ones its source informs. */
    val alternativeTitles: List<String> = emptyList(),
    /** Only for a library work; the routes leave it out for readers. */
    val editing: WorkEditingView? = null,
)
