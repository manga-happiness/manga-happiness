package app.mangahappiness.application.models

/** A library work the import can assign items to. */
data class ImportWork(
    val libraryId: String,
    val title: String,
    val sourceId: String,
    /** Whether the work is NSFW, so the review can hide it among the suggestions. */
    val nsfw: Boolean = false,
    /** Its other names, so the review finds it by any of them. */
    val alternativeTitles: List<String> = emptyList(),
)
