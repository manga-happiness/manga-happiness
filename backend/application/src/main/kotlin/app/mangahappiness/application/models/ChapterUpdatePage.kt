package app.mangahappiness.application.models

data class ChapterUpdatePage(
    val items: List<ChapterUpdate>,
    val nextCursor: String?,
)
