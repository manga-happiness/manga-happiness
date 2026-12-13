package app.mangahappiness.application.models

/** A server catalog work offered as a destination in the personal review. */
data class MihonCatalogWork(
    val libraryId: String,
    val sourceId: String,
    val mangaId: String,
    val title: String,
    /** Whether the work is NSFW, so the review can hide it among the suggestions. */
    val nsfw: Boolean = false,
    val coverUrl: String? = null,
    val url: String? = null,
)
