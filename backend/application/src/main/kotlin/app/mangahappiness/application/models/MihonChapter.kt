package app.mangahappiness.application.models

/** One chapter of a Mihon backup work; [lastPageRead] is a 0-based page of the source. */
data class MihonChapter(
    val url: String,
    val name: String,
    val scanlator: String? = null,
    val read: Boolean = false,
    val bookmark: Boolean = false,
    val lastPageRead: Long = 0,
    val dateFetch: Long = 0,
    val dateUpload: Long = 0,
    val chapterNumber: Float = -1f,
    val sourceOrder: Long = 0,
)
