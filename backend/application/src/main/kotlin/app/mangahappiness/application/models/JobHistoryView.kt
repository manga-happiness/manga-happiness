package app.mangahappiness.application.models

/** One page of the public download history with the counts of the whole queue. */
data class JobHistoryView(
    val jobs: List<JobView>,
    val total: Int,
    val unfinished: Int,
    val completed: Int,
    val waiting: Int,
    val finished: Int,
)
