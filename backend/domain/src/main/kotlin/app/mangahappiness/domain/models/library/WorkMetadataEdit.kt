package app.mangahappiness.domain.models.library

/**
 * What a person wants a library work to show. A null [title] or [description] follows the source;
 * an empty description means the work has none. [alternativeTitles] is the whole list the person
 * left, compared with the names the work shows now.
 */
data class WorkMetadataEdit(
    val title: String?,
    val description: String?,
    val alternativeTitles: List<String>,
)
