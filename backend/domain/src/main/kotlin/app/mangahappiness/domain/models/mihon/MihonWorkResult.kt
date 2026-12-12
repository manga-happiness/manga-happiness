package app.mangahappiness.domain.models.mihon

/** The outcome of one applied work, counted for the report. */
data class MihonWorkResult(
    val chaptersApplied: Int = 0,
    val chaptersUnmatched: Int = 0,
    val categoriesAdded: Int = 0,
    val admitted: Boolean = false,
    val error: String? = null,
)
