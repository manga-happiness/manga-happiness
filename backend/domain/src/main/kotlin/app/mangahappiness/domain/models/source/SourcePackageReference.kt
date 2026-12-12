package app.mangahappiness.domain.models.source

/** Opaque package offer reference used by distribution infrastructure. */
data class SourcePackageReference(
    val json: String,
) {
    init {
        require(json.isNotBlank())
    }

    override fun toString(): String = "SourcePackageReference(opaque)"
}
