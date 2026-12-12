package app.mangahappiness.application.models

data class ReadaheadWatch(
    val imageCount: Int,
    val origin: ReaderOrigin,
    val wasRead: Boolean,
    val fired: Boolean = false,
)
