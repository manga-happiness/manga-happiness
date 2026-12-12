package app.mangahappiness.domain.models.source

/** A normalized SDK reference serialized without interpretation of source metadata. */
data class SourceReference(
    val sourceId: String,
    val id: String,
    val json: String,
    val url: String? = null,
) {
    init {
        require(sourceId.isNotBlank() && id.isNotBlank() && json.isNotBlank())
    }
}
