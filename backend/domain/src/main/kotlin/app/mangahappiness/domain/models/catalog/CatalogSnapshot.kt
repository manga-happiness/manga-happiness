package app.mangahappiness.domain.models.catalog

data class CatalogSnapshot(
    val details: MangaDetails,
    val obtainedAt: Long,
    val chaptersObtainedAt: Long? = obtainedAt,
)
