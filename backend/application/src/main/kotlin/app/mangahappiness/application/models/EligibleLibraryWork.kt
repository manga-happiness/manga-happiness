package app.mangahappiness.application.models

data class EligibleLibraryWork(
    val libraryId: String,
    val sourceId: String,
    val title: String,
    val coverUrl: String?,
)
