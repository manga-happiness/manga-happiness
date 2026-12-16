package app.mangahappiness.domain.models.library

/** A page of the works of a chapter check, in check order; [next] continues after it, null at the end. */
data class ChapterCheckItemPage(
    val items: List<ChapterCheckItem>,
    val next: String? = null,
)
