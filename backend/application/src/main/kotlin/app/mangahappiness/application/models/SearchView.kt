package app.mangahappiness.application.models

data class SearchView(
    val items: List<MangaView>,
    val page: Int,
    val hasNextPage: Boolean,
)
