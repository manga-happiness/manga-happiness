package app.mangahappiness.application.models

import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails

/**
 * A work of the backup's server library and the decision about it: whether it stays, and the work
 * of another source it moves to ([replacement], with the chapter list read from that source).
 */
data class RestoreWork(
    val libraryId: String,
    val title: String,
    val sourceId: String?,
    val mangaId: String?,
    val chapters: List<RestoreChapterRef>,
    val selected: Boolean = true,
    val replacement: MangaDetails? = null,
    val mangaSnapshot: Manga? = null,
    /** A person chose the name, which stays with another source. */
    val titleChosen: Boolean = false,
) {
    /** The source the restored work will use. */
    val targetSourceId: String? get() = replacement?.manga?.reference?.sourceId ?: sourceId
}
