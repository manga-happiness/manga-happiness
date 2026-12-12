package app.mangahappiness.application.models

/** A tracker link of a Mihon work: [syncId] 1 MyAnimeList, 2 AniList, 3 Kitsu; [mediaId] the remote work. */
data class MihonTracking(
    val syncId: Int,
    val mediaId: Long,
    val libraryId: Long = 0,
    val trackingUrl: String = "",
    val title: String = "",
    val lastChapterRead: Float = 0f,
)
