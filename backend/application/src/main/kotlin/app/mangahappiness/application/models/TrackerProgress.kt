package app.mangahappiness.application.models

/** An account's aggregated progress on one remote work; [status] is the provider's own list status. */
data class TrackerProgress(
    val chaptersRead: Int,
    val status: String? = null,
    val totalChapters: Int? = null,
)
