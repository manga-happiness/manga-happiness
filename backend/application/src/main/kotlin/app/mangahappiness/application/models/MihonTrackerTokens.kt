package app.mangahappiness.application.models

/**
 * The private tracker credentials of a backup, by Mihon `syncId` (1 MyAnimeList, 2 AniList,
 * 3 Kitsu). They never reach responses, logs or the review data; the text form shows only the
 * providers.
 */
class MihonTrackerTokens(
    val bySyncId: Map<Int, TrackerCredentials>,
) {
    override fun toString(): String = "MihonTrackerTokens(${bySyncId.keys.sorted()})"

    override fun equals(other: Any?): Boolean = other is MihonTrackerTokens && other.bySyncId.keys == bySyncId.keys

    override fun hashCode(): Int = bySyncId.keys.hashCode()
}
