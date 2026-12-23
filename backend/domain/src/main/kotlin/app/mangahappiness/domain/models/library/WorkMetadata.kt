package app.mangahappiness.domain.models.library

import app.mangahappiness.domain.models.catalog.Manga

/**
 * What the source says about a library work and what a person chose instead. The work's snapshot
 * already shows the chosen values; these tell them apart from the source's.
 */
data class WorkMetadata(
    val sourceTitle: String,
    val sourceDescription: String?,
    /** A person chose the name, by editing it or by keeping it in a migration. */
    val titleChosen: Boolean = false,
    val descriptionChosen: Boolean = false,
    /** The other names the work is shown and found by, without the removed ones and the shown name. */
    val alternativeTitles: List<String> = emptyList(),
    /** Advances with every edit, migration and change of the alternative names. */
    val revision: Long = 1,
) {
    companion object {
        /** A work nobody edited, as its source gives it. */
        fun of(manga: Manga) = WorkMetadata(manga.title, manga.description)
    }
}
