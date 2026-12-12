package app.mangahappiness.domain.models.catalog

data class CatalogSearch(
    val context: CatalogContext,
    val query: String,
    val page: Int,
    val filters: Map<String, Any?>,
)
