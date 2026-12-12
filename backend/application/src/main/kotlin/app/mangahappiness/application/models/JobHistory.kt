package app.mangahappiness.application.models

import app.mangahappiness.domain.models.download.DownloadJob

/**
 * One page of the download history, newest admission first, with the number of jobs that match the
 * filter ([total]) and the counts of the whole queue: unfinished, completed, waiting for a person and
 * finished (which the history can clear).
 */
data class JobHistory(
    val jobs: List<DownloadJob>,
    val total: Int,
    val unfinished: Int,
    val completed: Int,
    val waiting: Int,
    val finished: Int,
)
