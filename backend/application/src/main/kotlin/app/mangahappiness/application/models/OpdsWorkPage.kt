package app.mangahappiness.application.models

/** One page of works of an OPDS feed (library, search or category), numbered from 1. */
class OpdsWorkPage(
    val works: List<ReadingWork>,
    val page: Int,
    val hasNext: Boolean,
)
