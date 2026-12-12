package app.mangahappiness.application.models

/** One image of a verified chapter output; [id] names the content version and the position in it. */
class ReadingPage(
    val id: String,
    val index: Int,
    val width: Int,
    val height: Int,
    val contentType: String,
)
