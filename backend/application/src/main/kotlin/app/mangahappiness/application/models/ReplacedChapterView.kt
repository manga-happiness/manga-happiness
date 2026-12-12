package app.mangahappiness.application.models

/**
 * A library chapter the source replaced by a repost, shown with its replacement. It shares the
 * replacement's chapter key; [downloaded] says that files of this version itself exist, which also
 * count for the replacement. The other variants of a chapter number use the same view.
 */
data class ReplacedChapterView(
    val id: String,
    val name: String,
    val number: String?,
    val sourceId: String,
    val mangaId: String,
    val downloaded: Boolean,
    /** Whether the source still lists it, so it can be downloaded; never for a replaced version. */
    val availableAtSource: Boolean = false,
)
