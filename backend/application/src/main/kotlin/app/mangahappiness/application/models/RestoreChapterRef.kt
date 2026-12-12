package app.mangahappiness.application.models

/** A chapter of a work in the backup: its id, name, canonical number and platform key. */
data class RestoreChapterRef(
    val chapterId: String,
    val name: String,
    val numberCanonical: String?,
    val key: String?,
)
