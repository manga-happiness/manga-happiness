package app.mangahappiness.domain.models.mihon

/**
 * The destination of a backup work: a source work and, when it already exists, the server catalog
 * work ([libraryId]). A personal import always has [libraryId]. [reference] is the opaque source
 * reference the server import loads the details from before admitting a new work.
 */
data class MihonTarget(
    val sourceId: String,
    val mangaId: String,
    val libraryId: String? = null,
    val title: String? = null,
    val reference: String? = null,
) {
    init {
        require(sourceId.isNotBlank() && mangaId.isNotBlank())
    }
}
