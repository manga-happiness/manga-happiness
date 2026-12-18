package app.mangahappiness.application.models

/** One page of the library catalog in title order; [hasNextPage] is true when a later page has works. */
class ReadingCatalog(
    val works: List<ReadingWorkSummary>,
    val page: Int,
    val size: Int,
    val hasNextPage: Boolean,
)
