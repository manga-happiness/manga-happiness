package app.mangahappiness.application.models

/** One search result of a provider, with the metadata it gives to tell works apart; editorial content as received. */
data class TrackerWork(
    val remoteId: String,
    val title: String,
    val alternativeTitles: List<String> = emptyList(),
    val format: String? = null,
    val year: Int? = null,
    val chapters: Int? = null,
    val volumes: Int? = null,
    val coverUrl: String? = null,
    val url: String? = null,
)
