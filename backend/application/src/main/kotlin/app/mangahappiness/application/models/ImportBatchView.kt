package app.mangahappiness.application.models

import app.mangahappiness.domain.models.imports.ChapterImportSession

/**
 * An import session as the queue, the history and the drafts list it: the username of its owner,
 * its item counts, the titles of the works it goes into and whether the queue is applying it now
 * ([running], also while a pause or a cancellation waits for the current chapter), and whether its
 * failed chapters can be imported again from the files it kept ([retryable]).
 */
data class ImportBatchView(
    val session: ChapterImportSession,
    val ownerName: String?,
    val counts: ImportItemCounts,
    val titles: List<String>,
    val running: Boolean,
    val retryable: Boolean = false,
)
