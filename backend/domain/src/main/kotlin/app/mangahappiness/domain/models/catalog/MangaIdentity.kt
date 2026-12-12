package app.mangahappiness.domain.models.catalog

/** Source-local IDs are text, including upstream unsigned 64-bit identifiers. */
data class MangaIdentity(
    val sourceId: String,
    val mangaId: String,
) {
    init {
        require(sourceId.isNotBlank() && mangaId.isNotBlank())
    }
}
