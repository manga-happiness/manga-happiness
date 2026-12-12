package app.mangahappiness.application.models

/** A work of the live server library, by its library id and source binding, as the restore found it. */
data class RestoreLiveWork(
    val libraryId: String,
    val sourceId: String?,
    val mangaId: String?,
)
