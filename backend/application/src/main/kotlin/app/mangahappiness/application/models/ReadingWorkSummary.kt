package app.mangahappiness.application.models

/**
 * A work as the catalog lists it, read from the library's columns only: its title, whether it is
 * NSFW (its own classification, otherwise its installed source's) and its recorded cover.
 */
class ReadingWorkSummary(
    val libraryId: String,
    val title: String,
    val nsfw: Boolean,
    val cover: StoredCover?,
)
