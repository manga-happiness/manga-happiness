package app.mangahappiness.application.models

data class ChapterUpdateSlice(
    val items: List<ChapterUpdate>,
    val next: ChapterUpdatePosition?,
)
