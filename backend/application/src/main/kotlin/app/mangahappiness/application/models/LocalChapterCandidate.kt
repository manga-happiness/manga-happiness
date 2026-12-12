package app.mangahappiness.application.models

/** What `toLocal` answered for one upstream chapter: a chapter ID, only its number, or nothing. */
data class LocalChapterCandidate(
    val url: String,
    val chapterId: String? = null,
    val number: String? = null,
)
