package app.mangahappiness.domain.models.catalog

data class MangaPage(
    val items: List<Manga>,
    val page: Int,
    val hasNextPage: Boolean,
)
