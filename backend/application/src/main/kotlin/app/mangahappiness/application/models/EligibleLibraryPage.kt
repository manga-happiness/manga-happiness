package app.mangahappiness.application.models

data class EligibleLibraryPage(
    val items: List<EligibleLibraryWork>,
    val hasMore: Boolean,
    val serverEmpty: Boolean,
    val total: Int,
)
