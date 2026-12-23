package app.mangahappiness.application.models

data class LibraryCandidate(
    val libraryId: String,
    val sourceId: String,
    val title: String,
    val hasSourceCover: Boolean,
    /** Whether the work is NSFW, as `WorkNsfwBusinessService` decides it. */
    val nsfw: Boolean = false,
    /** The alternative names searches also match, already folded as they compare them. */
    val alternativeTitles: List<String> = emptyList(),
)
