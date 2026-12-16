package app.mangahappiness.domain.models.catalog

import app.mangahappiness.domain.models.source.SourceReference

data class Manga(
    val reference: SourceReference,
    val title: String,
    val coverUrl: String? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    /** `ongoing`, `completed`, `hiatus`, `cancelled` or `unknown`, as the source reports it. */
    val status: String? = null,
) {
    /** Whether the source reports the work as finished, so scheduled chapter checks skip it. */
    val completed: Boolean get() = status == COMPLETED

    companion object {
        const val COMPLETED = "completed"
        const val CANCELLED = "cancelled"
        const val HIATUS = "hiatus"
    }
}
