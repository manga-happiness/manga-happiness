package app.mangahappiness.domain.models.source

data class SourcePage(
    val reference: SourceReference,
    val chapterId: String,
    val index: Int,
)
