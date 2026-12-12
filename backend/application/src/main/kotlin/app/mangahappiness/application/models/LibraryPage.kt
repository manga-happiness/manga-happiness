package app.mangahappiness.application.models

data class LibraryPage<T>(
    val items: List<T>,
    val hasMore: Boolean,
    val libraryEmpty: Boolean,
    val total: Int,
)
