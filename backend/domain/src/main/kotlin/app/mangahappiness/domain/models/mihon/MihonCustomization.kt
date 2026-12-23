package app.mangahappiness.domain.models.mihon

/**
 * What a person customized of a work in Mihon or Komikku, with the alternative names of the file. A
 * null [title] or [description] follows the source; an empty description means none.
 */
data class MihonCustomization(
    val title: String? = null,
    val description: String? = null,
    val alternativeTitles: List<String> = emptyList(),
) {
    val empty: Boolean get() = title == null && description == null && alternativeTitles.isEmpty()
}
