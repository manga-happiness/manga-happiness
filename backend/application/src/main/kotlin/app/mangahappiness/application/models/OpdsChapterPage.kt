package app.mangahappiness.application.models

/** One page of an OPDS chapter feed paginated by an opaque cursor (history, updates); [next] is null at the end. */
class OpdsChapterPage(
    val chapters: List<OpdsChapter>,
    val next: String?,
)
