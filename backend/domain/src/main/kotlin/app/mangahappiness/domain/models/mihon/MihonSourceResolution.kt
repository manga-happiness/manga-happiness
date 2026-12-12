package app.mangahappiness.domain.models.mihon

/**
 * An upstream source of the backup: the installed source chosen for it ([sourceId]), the installed
 * candidates declaring the same ID, and, for the server import, the repository offers that could
 * install one ([offers], opaque offer IDs kept by the session so only they can be installed).
 */
data class MihonSourceResolution(
    val upstreamId: String,
    val name: String,
    val state: MihonSourceState,
    val sourceId: String? = null,
    val candidates: List<String> = emptyList(),
    val offers: List<MihonSourceOffer> = emptyList(),
)
