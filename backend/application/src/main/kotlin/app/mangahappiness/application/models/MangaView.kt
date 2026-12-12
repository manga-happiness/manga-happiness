package app.mangahappiness.application.models

data class MangaView(
    val sourceId: String,
    val id: String,
    val title: String,
    val coverUrl: String?,
    val description: String?,
    val genres: List<String>,
    val url: String? = null,
    val inLibrary: Boolean = false,
    val libraryId: String? = null,
    val librarySourceId: String? = null,
    val bindingRevision: Long? = null,
    /** The categories of a library work. */
    val categories: List<String> = emptyList(),
    /** Whether the work is NSFW: a library work's effective value, otherwise its installed source's. */
    val nsfw: Boolean = false,
    /** A library work's own classification (`YES`, `NO` or `INHERIT`); null outside the library. */
    val nsfwClassification: String? = null,
)
