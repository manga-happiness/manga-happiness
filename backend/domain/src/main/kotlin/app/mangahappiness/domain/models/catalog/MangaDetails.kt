package app.mangahappiness.domain.models.catalog

data class MangaDetails(
    val manga: Manga,
    val chapters: List<Chapter>,
    val sourceRevision: String? = null,
)
