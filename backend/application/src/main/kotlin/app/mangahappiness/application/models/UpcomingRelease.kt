package app.mangahappiness.application.models

data class UpcomingRelease(
    val libraryId: String,
    val sourceId: String,
    val title: String,
    val nextCheckAt: Long,
    val coverUrl: String? = null,
)
