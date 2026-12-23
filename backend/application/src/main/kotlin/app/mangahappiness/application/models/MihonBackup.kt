package app.mangahappiness.application.models

/**
 * The parts of a Mihon backup this application uses. [ignored] counts the data without an
 * equivalent by kind (see the constants); [trackerTokens] keeps the private tracker tokens only
 * until the personal import separates them from the review data.
 */
data class MihonBackup(
    val works: List<MihonWork>,
    val categories: List<MihonCategory> = emptyList(),
    val sources: List<MihonSource> = emptyList(),
    val trackerTokens: MihonTrackerTokens = MihonTrackerTokens(emptyMap()),
    val ignored: Map<String, Int> = emptyMap(),
) {
    companion object {
        const val BOOKMARKS = "bookmarks"
        const val NOTES = "notes"

        /** Works with a customized cover, author, artist, genres or status. */
        const val CUSTOM_METADATA = "customMetadata"

        /** Works whose customized name or description, or alternative names, the import did not apply. */
        const val WORK_NAMES = "workNames"
        const val READ_DURATION = "readDuration"
        const val TRACKER_STATUS = "trackerStatus"
        const val APP_PREFERENCES = "appPreferences"
        const val SOURCE_PREFERENCES = "sourcePreferences"
        const val EXTENSION_REPOSITORIES = "extensionRepositories"
        const val SAVED_SEARCHES = "savedSearches"
        const val FEEDS = "feeds"
        const val UNSUPPORTED_TRACKERS = "unsupportedTrackers"
    }
}
