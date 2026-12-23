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
    /** The other names the source informs, as it wrote them. */
    val alternateTitles: List<String> = emptyList(),
    /** The title the source gives the work, when the library shows another one; null when [title] is the source's. */
    val sourceTitle: String? = null,
) {
    /** The title chapter numbers are recognized with: the source writes its own title in the chapter names. */
    val recognizedTitle: String get() = sourceTitle ?: title

    /** Whether the source reports the work as finished, so scheduled chapter checks skip it. */
    val completed: Boolean get() = status == COMPLETED

    companion object {
        const val COMPLETED = "completed"
        const val CANCELLED = "cancelled"
        const val HIATUS = "hiatus"
    }
}
