package app.mangahappiness.application.models

/** The images of the output selected for [chapterId], in reading order, in content [version]. */
class ReadingPages(
    val chapterId: String,
    val version: String,
    val pages: List<ReadingPage>,
)
