package app.mangahappiness.application.models

/** The OPDS feed of one work: the work and one page of its readable chapters in reading order. */
class OpdsWorkFeed(
    val work: ReadingWork,
    val chapters: List<OpdsChapter>,
    val page: Int,
    val hasNext: Boolean,
)
