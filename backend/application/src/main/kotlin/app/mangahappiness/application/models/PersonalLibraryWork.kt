package app.mangahappiness.application.models

data class PersonalLibraryWork(
    val libraryId: String,
    val librarySourceId: String,
    val title: String,
    val coverUrl: String?,
    val serverCategoryIds: Set<String>,
    val personalCategoryIds: Set<String>,
)
